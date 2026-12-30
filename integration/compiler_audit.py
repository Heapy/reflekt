"""Independent, targeted compiler observations. No campaign scores or deductions."""
from argparse import ArgumentParser
from hashlib import sha256
import json
import os
from pathlib import Path
import subprocess
from tempfile import TemporaryDirectory
from zipfile import ZipFile

import binary_arguments
import compiler_profile_history as history
from compiler_campaign import build_plan, inputs
from compiler_observability import suite_coverage, write_map
from compiler_mutation.evidence import save
from compiler_mutation.plan import TOOLS, VERSIONS, digest, file_hash, java_tools, write_selection
from compiler_mutation.runner import JVM, MARKER, Payload, SampleError, artifact, execute
from compiler_profile_diagnostics import emitted, observations as diagnostic_values
from compiler_profile_inputs import (
    ADAPTER, ADAPTER_PROFILES, ADDITIONAL_SOURCES, CATALOG, FALLBACK, FIXTURES, GENERATORS,
    INCLUDES, INDEXED_LIBRARIES, JAVA_LIBRARIES, LIBRARIES, LITE_PROFILES, OWNER_PROFILES, PARTIAL, PORTABLE_PROFILES, PROFILES,
    PORTABLE_READERS, REPLACEMENTS, dependencies, member_contract, module_paths, owner_dispatch, projection_views,
    source_hashes, units,
)


def sample(log, expected):
    lines = [line for line in log.splitlines() if not line.startswith("Picked up JAVA_TOOL_OPTIONS:")]
    if (len(lines) != 1 or lines[0].count("|") != expected.count("|")
            or lines[0].partition("|")[0] != expected.partition("|")[0] or not all(lines[0].split("|"))):
        raise SampleError("Missing, malformed or repeated application output")
    return lines[0]


def compile_source(cp, src, dest, log, plugin=None, extra=(), profile=None, launch=execute):
    args = [*JVM, "-Xmx1536m", "-cp", cp["compiler"], "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
            "-no-stdlib", "-no-reflect", "-jvm-target", "17", "-Xverify-ir=error", "-d", dest]
    portable = profile in PORTABLE_PROFILES
    if plugin:
        args.append(f"-Xplugin={plugin}")
        flags = ("mode=REPORT", "rewriteReflection=true", "jvmIndex=true", "traceDecisions=true")
        if profile == "related-indexed":
            flags += ("disabledOptimizations=QUERY_SPECIALIZATION",)
        if profile == "exact-lookup":
            flags += ("disabledOptimizations=MEMBER_LOOKUP_FUSION|QUERY_SPECIALIZATION",)
        if profile == "class-queries":
            flags += ("disabledOptimizations=QUERY_SPECIALIZATION|CONSTANT_FOLDING|DIRECT_INVOCATION",)
        if portable:
            flags = ("jvmIndex=false", "portable=true")
            if profile in PORTABLE_READERS:
                flags += ("mode=REPORT",)
                if src.stem == PORTABLE_READERS[profile]:
                    args.append("-version")  # Require an independent INFO from this K2 invocation.
        for value in flags:
            args.extend(["-P", "plugin:io.heapy.reflekt:" + value])
        if profile in INCLUDES:
            args.extend(["-P", "plugin:io.heapy.reflekt:indexIncludes=" + INCLUDES[profile]])
    paths = [cp["runtime"], cp["dsl"], *extra]
    if profile in LITE_PROFILES:
        paths.append(cp["lite"])
        if plugin:
            paths.append(cp["bridge"])
    elif not plugin or profile not in OWNER_PROFILES:
        paths.insert(0, cp["full"])
    if src.name == "Serializable.kt":
        paths.append(cp["serde"])
        args.append("-Xplugin=" + cp["encoder"])
        if plugin:
            args.append("-Xcompiler-plugin-order=org.jetbrains.kotlinx.serialization>io.heapy.reflekt")
    # Compile portable helpers once, with the consumer. Repeating them shadows the binary declarations.
    publish = (profile in PORTABLE_READERS or profile == "portable-tags") and src.stem == PROFILES[profile][0]
    sources = [CATALOG] if portable and not publish else []
    if not publish and profile in ADDITIONAL_SOURCES:
        sources.append(ADDITIONAL_SOURCES[profile])
    sources.append(src)
    return launch([*args, "-classpath", os.pathsep.join(map(str, paths)), *sources], log, 90)


def register_providers(target):
    providers = sorted(p.relative_to(target).with_suffix("").as_posix().replace("/", ".")
                       for p in target.rglob("ReflektIndex_*.class") if "$" not in p.name)
    if providers:
        service = target / "META-INF/services/io.heapy.reflekt.index.ReflektIndex"
        service.parent.mkdir(parents=True, exist_ok=True)
        service.write_text("".join(p + "\n" for p in providers))
    return providers


def support(root, name, cp, jar):
    if name in history.NAMES and not (root / "history-driver").exists():
        if compile_source(cp, FIXTURES / "History.kt", root / "history-driver", root / "driver.log",
                          extra=[cp["compiler"]]):
            raise ValueError("Could not compile the K2 incremental driver")
    adapter = root / "adapter"
    if name in PARTIAL and not adapter.exists():
        if compile_source(cp, ADAPTER, adapter, root / "fallback.log"):
            raise ValueError("Could not compile the production fallback")
    libraries = dependencies(root, name)
    if libraries and not libraries[0].exists():
        library = LIBRARIES[name]
        # Freeze the dependency with the original plugin. Only its consumer is instrumented or mutated.
        indexed = name in INDEXED_LIBRARIES
        target = libraries[0]
        log = root / ((target.name if indexed else library.stem) + ".log")
        java = library if library.suffix == ".java" else JAVA_LIBRARIES.get(name)
        if library != java and compile_source(cp, library, target, log, plugin=jar if indexed else None):
            raise ValueError(f"Could not compile the dependency for {name}")
        if java:
            classpath = [str(target), cp["runtime"]]
            # PlatformNumbers uses the JetBrains nullability annotations pinned with K2.
            if name == "numeric-slots":
                classpath.append(cp["compiler"])
            args = ["javac", "--release", "17", "-proc:none", "-classpath", os.pathsep.join(classpath),
                    "-d", target, java]
            if execute(args, root / (java.stem + ".log"), 90):
                raise ValueError(f"Could not compile the Java dependency for {name}")
        if indexed and not register_providers(target):
            raise ValueError(f"No generated provider for {name}")
    return libraries


def observe_js(cp, path, plugin, launch):
    source, _, node, expected = PROFILES["js"]
    klib, target = path / "klib", path / "classes"
    args = [*JVM, "-Xmx1536m", "-cp", cp["compiler"], "org.jetbrains.kotlin.cli.js.K2JSCompiler",
            "-libraries", cp["js"], "-ir-output-name", source]
    flags = [f"-Xplugin={plugin}", "-P", "plugin:io.heapy.reflekt:portable=true"] if plugin else []
    log = path / (source + ".log")
    status = launch([*args, "-ir-output-dir", klib, "-Xverify-ir=error", *flags,
                      CATALOG, FIXTURES / (source + ".kt")], log, 120)
    if status:
        return dict(status="compiler_error", exit=status, unit=source)
    archive = klib / (source + ".klib")
    status = launch([*args, "-Xir-produce-js", f"-Xinclude={archive}", "-ir-output-dir", target, "-main", "call"],
                     path / "link.log", 180)
    if status:
        return dict(status="compiler_error", exit=status, unit="link")
    runtime = path / "application.log"
    status = launch([node, target / (source + ".js"), "plugin" if plugin else "oracle"], runtime, 30)
    if status:
        return dict(status="application_error", exit=status)
    with ZipFile(archive) as entries:
        contents = digest({n: sha256(entries.read(n)).hexdigest() for n in entries.namelist()})
    return dict(status="ok", values={"application": sample(runtime.read_text(), expected)}, caller=None,
                hits={source: sorted(map(int, MARKER.findall(log.read_text())))}, artifact=artifact(target), klib=contents)


def observe(cp, path, name, plugin, extra, launch, controls):
    _, caller, entrypoint, _ = PROFILES[name]
    path.mkdir()
    if name == "js":
        return observe_js(cp, path, plugin, launch)
    if name in history.NAMES:
        error = history.run(cp, path, plugin, launch, controls, register_providers, name)
        if error:
            return error
        logs = {p.stem: p.read_text() for p in path.glob("*.log")}
        result = observations(name, logs.pop("application"), logs, plugin, version=controls.name)
        if result["status"] == "ok":
            result.update(artifact=artifact(path / "classes"), caller=None)
        return result
    target = path / "classes"
    logs = {}
    sources = units(name)
    producer, consumer = module_paths(name, target)
    # A new library release must compile without its clients or the old library.
    follow_up = [] if name in REPLACEMENTS else [producer]
    for i, unit in enumerate(sources):
        log = path / (unit + ".log")
        src = FIXTURES / (unit + ".kt")
        if unit in GENERATORS:
            src = path / src.name
            src.write_text(GENERATORS[unit]())
        status = compile_source(cp, src, consumer if i else producer, log, plugin, follow_up if i else extra, name, launch)
        logs[unit] = log.read_text()
        if status:
            return dict(status="compiler_error", exit=status, unit=unit)
    # Keep compile-only markers and superseded libraries off the runtime classpath.
    outputs = list(dict.fromkeys((producer, consumer)))
    paths = [*outputs, cp["runtime"], cp["dsl"]]
    if name not in PORTABLE_READERS and name not in REPLACEMENTS:
        paths.extend(extra)
    if caller:
        frozen = controls / name / "caller"
        if not plugin and compile_source(cp, FIXTURES / (caller + ".kt"), frozen, path / "caller.log",
                                         extra=outputs, launch=launch):
            raise ValueError("Unmodified binary caller failed to compile")
        paths.insert(0, frozen)
    if plugin and name in PARTIAL:
        paths.extend([controls / "adapter", FALLBACK / "resources"])
    if name in LITE_PROFILES:
        paths.append(cp["lite"])
        if plugin:
            paths.append(cp["bridge"])
    elif not plugin or name in PARTIAL:
        paths.append(cp["full"])
    if name == "serialization":
        paths.append(cp["serde"])
    if plugin:
        for output in outputs:
            register_providers(output)
    runtime = path / "application.log"
    status = launch([*JVM, "-Xverify:all", "-Xmx512m", "-cp", os.pathsep.join(map(str, paths)),
                      entrypoint, "plugin" if plugin else "oracle"], runtime, 30)
    if status:
        return dict(status="application_error", exit=status)
    result = observations(name, runtime.read_text(), logs, plugin, version=controls.name)
    if result["status"] == "ok":
        result.update(artifact=artifact(target), caller=artifact(frozen) if caller else None)
    return result


def observations(name, runtime, logs, plugin, *, version=None):
    observed = sample(runtime, PROFILES[name][-1])
    if name in history.NAMES:
        logs = history.validate(logs, observed, sample, plugin, name)
    if name == "member-contract":
        observed = member_contract(observed, version)
    elif name == "binary-arguments":
        observed = binary_arguments.comparable(observed, version)
    elif name == "method-owners":
        observed = owner_dispatch(observed, version)
    elif name == "projection-views":
        observed = projection_views(observed, version)
    values = {"application": observed}
    if plugin:
        try:
            values.update(emitted(name, logs, version))
        except ValueError as failure:
            return dict(status="report_error", reason=str(failure))
    hits = {key: sorted(map(int, MARKER.findall(text))) for key, text in logs.items()}
    return dict(status="ok", values=values, hits=hits)


def attempt(cp, path, name, plugin, extra, *, launch=execute, controls=None):
    try:
        row = observe(cp, path, name, plugin, extra, launch, controls or path.parents[1])
    except subprocess.TimeoutExpired:
        row = dict(status="timed_out")
    except SampleError as failure:
        row = dict(status="harness_error", reason=str(failure))
    save(path / "receipt.json", dict(row, logs={p.name: file_hash(p) for p in sorted(path.glob("*.log"))}))
    return row


def strip(result):
    return {key: value for key, value in result.items() if key != "hits"}


def baseline(name, oracle, control, coverage, count):
    expected = {"application": PROFILES[name][-1]}
    failures = []
    for role, row in (("oracle", oracle), ("control", control), ("coverage", coverage)):
        if row["status"] != "ok":
            unit = f"[{row['unit']}]" if "unit" in row else ""
            code = f" exit {row['exit']}" if "exit" in row else ""
            failures.append(f"{role}={row['status']}{unit}{code}")
    if failures:
        raise ValueError(f"{name} control execution failed ({', '.join(failures)})")
    if oracle.get("values") != expected or oracle.get("caller") != control.get("caller"):
        raise ValueError(f"{name} Full oracle or unmodified caller mismatch")
    expected.update(diagnostic_values(name))
    if control.get("values") != expected or strip(control) != strip(coverage):
        raise ValueError(f"{name} Reflekt or coverage control mismatch")
    if any(oracle["hits"].values()) or any(control["hits"].values()) or coverage["hits"].keys() != control["hits"].keys():
        raise ValueError("Invalid instrumentation controls")
    hits = coverage["hits"]
    if not any(hits.values()) or any(len(set(h)) != len(h) or set(h) - set(range(count)) for h in hits.values()):
        raise ValueError("Out-of-range, missing or duplicate markers")
    return hits


def classify(before, hits, slot, marked, plain=None):
    if marked["status"] != "ok":
        return marked
    if not any(slot in phase for phase in hits.values()):
        raise ValueError("Uncovered site has a trial")
    if marked["hits"] != {unit: [slot] if slot in touched else [] for unit, touched in hits.items()}:
        raise ValueError("Mutant did not hit exactly the planned phases")
    if marked["caller"] != before["caller"] or marked["values"].keys() != before["values"].keys():
        raise ValueError("Caller or observation contract changed")
    changed = {key: [v, marked["values"][key]] for key, v in before["values"].items() if v != marked["values"][key]}
    if not changed:
        return dict(status="survived")
    if plain is None:
        return dict(status="repeat")
    if (plain["status"] != "ok" or plain["hits"].keys() != hits.keys()
            or any(plain["hits"].values()) or strip(marked) != strip(plain)):
        return dict(status="unstable", repeat=plain["status"])
    return dict(status="value_change" if "application" in changed else "diagnostic_change", witnesses=changed)


def inspect(root, name, cp, version, jar, payload, sites, count, work):
    extra = support(root, name, cp, jar)
    directory = root / name
    directory.mkdir()
    variant = work / "variant.jar"

    def run(label, plugin):
        return attempt(cp, directory / label, name, plugin, extra)

    payload.write(version, variant)
    oracle, original, coverage = run("oracle", None), run("control", jar), run("coverage", variant)
    hits = baseline(name, oracle, original, coverage, count)
    results = {}
    for key, (slot, owner) in sites.items():
        trial = dict(status="uncovered")
        if any(slot in phase for phase in hits.values()):
            payload.write(version, variant, slot, owner)
            observed = run(key + "-marked", variant)
            trial = classify(original, hits, slot, observed)
            if trial["status"] == "repeat":
                payload.write(version, variant, slot, owner, "plain")
                trial = classify(original, hits, slot, observed, run(key + "-plain", variant))
        print(version, name, key, trial, flush=True)
        results[key] = trial
    if original != run("restored", jar):
        raise ValueError("Restored compiler did not reproduce the original response")
    return results, sorted({slot for phase in hits.values() for slot in phase})


def requests(plan, arguments, coverage=False):
    if coverage:
        if len(set(arguments)) != len(arguments) or set(arguments) - {*PROFILES, "suite"}:
            raise ValueError("Coverage needs distinct profile names without mutation IDs")
        return {name: {} for name in arguments}
    selected = {key: i for i, key in enumerate(plan["selected"])}
    owners = {s["id"]: s["owner"] for s in plan["sites"]}
    groups = {}
    for arg in arguments:
        name, _, keys = arg.partition("=")
        if name not in PROFILES or name in groups:
            raise ValueError(f"Unknown or repeated profile {name}")
        sites = {}
        for key in keys.split(","):
            if key not in selected or key in sites:
                raise ValueError(f"Unknown or duplicate site {key}")
            sites[key] = selected[key], owners[key]
        groups[name] = sites
    return groups


def load_adapters(cp, path):
    adapters = json.loads(path.read_text())
    if set(adapters) != set(VERSIONS):
        raise ValueError("Both K2 adapter classpaths are required")
    for v, row in adapters.items():
        names = {key: sorted(Path(p).name for p in value.split(os.pathsep)) for key, value in row.items()}
        if set(row) != {"lite", "bridge", "serde", "encoder"} or not (
            names["lite"] == sorted(["kotlinx.reflect.lite-1.2.0-RC.jar", f"kotlin-metadata-jvm-{v}.jar"])
            and len(names["bridge"]) == 1 and names["bridge"][0].startswith("reflekt-lite-")
            and names["serde"] == ["kotlinx-serialization-core-jvm-1.11.0.jar"]
            and names["encoder"] == [f"kotlin-serialization-compiler-plugin-embeddable-{v}.jar"]
        ):
            raise ValueError(f"Unexpected adapter inputs for {v}: {names}")
        cp[v].update(row)


def main():
    parser = ArgumentParser(description=__doc__)
    parser.add_argument("--jar", type=Path, required=True)
    parser.add_argument("--inputs", type=Path, default=TOOLS / "build/inputs.json")
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--adapters", type=Path, default=TOOLS / "build/adapters.json")
    parser.add_argument("--js-inputs", type=Path, default=TOOLS / "build/js.json")
    parser.add_argument("--map-only", action="store_true", help="Only profile control coverage, no mutant execution")
    parser.add_argument("cases", nargs="+", help="PROFILE=id[,id...] or bare profile names with --map-only")
    args = parser.parse_args()
    out, jar = args.out.resolve(), args.jar.resolve()
    out.mkdir(parents=True)
    cp, compiler = inputs(args.inputs)
    with TemporaryDirectory(dir=out) as tmp:
        work = Path(tmp)
        if any(case.partition("=")[0] in ADAPTER_PROFILES for case in args.cases):
            load_adapters(cp, args.adapters)
        if any(case.partition("=")[0] == "js" for case in args.cases):
            libraries = json.loads(args.js_inputs.read_text())
            for v in VERSIONS:
                if set(libraries[v]) != {"js"} or Path(libraries[v]["js"]).name != f"kotlin-stdlib-js-{v}.klib":
                    raise ValueError(f"Wrong JS standard library for {v}")
                cp[v].update(libraries[v])
        plan = build_plan(jar, cp, compiler, work, "full", timeout=None)
        groups = requests(plan, args.cases, args.map_only)
        save(out / "audit.json", dict(purpose="reachability-only" if args.map_only else "targeted-no-score",
                                      plan=digest(plan), groups=groups,
                                      generated={unit + ".kt": sha256(generate().encode()).hexdigest()
                                                 for unit, generate in GENERATORS.items()
                                                 if any(unit == PROFILES[n][0] for n in groups if n != "suite")},
                                      sources=source_hashes()))
        keys = {slot for group in groups.values() for slot, owner in group.values()}
        selection = work / "selection.tsv"
        write_selection(plan, selection, keys)
        java_tools(jar, compiler, work, selection)
        payload = Payload(jar, work)
        results = {v: {} for v in VERSIONS}
        reach = {name: {} for name in groups}
        if "suite" in groups:
            reach["suite"] = suite_coverage(out, plan, cp, jar, payload, work)
        for version in VERSIONS:
            root = out / version
            root.mkdir(exist_ok=True)
            for name, sites in groups.items():
                if name != "suite":
                    results[version][name], reach[name][version] = inspect(
                        root, name, cp[version], version, jar, payload, sites, len(plan["selected"]), work)
        print(write_map(out, plan, reach))
        if args.map_only:
            return 0
        save(out / "outcomes.json", results)
        if results[VERSIONS[0]] != results[VERSIONS[1]]:
            raise ValueError("K2 versions disagree. Inspect both sets of receipts.")
        return int(any(r["status"] not in ("value_change", "diagnostic_change") for group in results[VERSIONS[0]].values()
                       for r in group.values()))


if __name__ == "__main__":
    raise SystemExit(main())
