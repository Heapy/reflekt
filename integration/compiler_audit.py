"""Independent, targeted compiler observations. No campaign scores or deductions."""
from argparse import ArgumentParser
from collections import Counter
from hashlib import sha256
import json
import os
from pathlib import Path
import re
import subprocess
from tempfile import TemporaryDirectory
from urllib.parse import unquote
from zipfile import ZipFile

from compiler_campaign import build_plan, inputs
from compiler_observability import suite_coverage, write_map
from compiler_mutation.evidence import save
from compiler_mutation.plan import ROOT, TOOLS, VERSIONS, digest, file_hash, java_tools, write_selection
from compiler_mutation.runner import JVM, MARKER, Payload, SampleError, artifact, execute, normalize
from decision_trace import read_trace
from mode_diagnostics import diagnostics

FIXTURES = ROOT / "integration/compiler_oracles"
FALLBACK = ROOT / "fallback/src/main"
OUTER = ROOT / "integration/app/src/main/kotlin/OuterDefaults.kt"
CATALOG = ROOT / "portable/catalog/src/commonMain/kotlin/Catalog.kt"
ADAPTER = FALLBACK / "kotlin/io/heapy/reflekt/fallback/FullFallback.kt"
SERVICE = FALLBACK / "resources/META-INF/services/io.heapy.reflekt.platform.PlatformFallback"
# Producer, optional unmodified caller, entrypoint, and an independently specified response.
PROFILES = {
    "enums": ("Enums", None, "boundary.EnumsKt", "enum.operations|PUBLIC|1|OUT|0|true"),
    "foreign": ("ForeignEnum", None, "kotlinx.reflect.lite.foreign.ForeignEnumKt", "enum.foreign|7|true"),
    "outer": ("OuterArguments", None, "boundary.OuterArgumentsKt",
              "outer.defaults|true|Ar1|C?|[r2, B, BC?, D]|AAr1Cr3|[1, 2, 3]"),
    "outer-local": ("OuterLocal", None, "boundary.OuterLocalKt", "outer.local|ABC/local|ABC/local"),
    "selectors": ("Selectors", None, "boundary.SelectorsKt", "selector.name|left|1|[left, right]|no match"),
    "partitions": ("Parts", "PartitionCaller", "boundary.PartitionCallerKt",
                   "index.parts|[First, Last]|97|4656|true"),
    "related": ("Related", None, "boundary.RelatedKt",
                "index.related|[written]|true|[Named, Nested]|Named|[code]|8|4"),
    "masks": ("Masks", None, "boundary.MasksKt", "mask.inherited|31|47|55"),
    "classes": ("Library", "Consumer", "boundary.ConsumerKt", "binary.descendants|1|[boundary.Draft, boundary.Ready]"),
    "arguments": ("Functions", "FunctionCaller", "boundary.FunctionCallerKt", "binary.arguments|[join[parts], keep[value]]"),
    "diagnostics": ("Diagnostics", None, "kotlinx.reflect.lite.foreign.DiagnosticsKt", "diagnostic.values|15"),
    "portable": ("Local", None, "boundary.LocalKt", "portable.local|[]"),
    "js": ("PortableJs", None, "node", "portable.js|1|1"),
    "lite": ("Lite", None, "boundary.LiteKt", "lite.literal|false|1"),
    "serialization": ("Serializable", None, "boundary.SerializableKt",
                      "serialization.parameters|[[INSTANCE, VALUE, VALUE, VALUE]]"),
    "literals": ("Literals", None, "boundary.LiteralsKt", "literal.metadata|[Named, Nested]|Named|[written]|[mutable]"),
    "hidden": ("Owner", None, "boundary.LookupKt", "binary.private|[hidden, visible]|visible|1"),
    "inherited": ("Inherited", None, "boundary.InheritedKt", "binary.inherited|[remote]"),
}
PROFILES["related-indexed"] = PROFILES["related"]
WARNINGS = {
    "hidden": ["declaredMemberFunctions"], "inherited": ["memberProperties"], "lite": [],
    "related": ["call"], "related-indexed": ["call"],
}
ENUM_WARNINGS = {"enums": [], "foreign": ["pigment"]}
PARTIAL = {"hidden", "inherited"}
WIRE = ["%7C", "%25", "%2C", "été"]


def wire(log):
    # All four public messages and the final total must survive before a missing trace is evidence.
    expected = "calls=4 constants=0 direct=0 standard=0 indexed=0 fallback=0 unsupported=4 supportedCoverage=0.0%"
    summaries = [line for line in log.splitlines() if "compilation report:" in line]
    if summaries != ["i: Reflekt compilation report: " + expected]:
        raise ValueError("Missing or unexpected diagnostic summary")
    messages = diagnostics(log, "REPORT")
    if [(op, reason) for _, _, _, op, reason in messages] != [
            (unquote(name), "unsupported operation requires JVM reflection") for name in WIRE]:
        raise ValueError("Incomplete unsupported-operation diagnostics")
    owner = "kotlinx.reflect.lite.foreign.Foreign"
    decisions = [line for line in log.splitlines() if "Reflekt decision " in line]
    if not decisions:
        return []
    names = []
    for ordinal, (line, message) in enumerate(zip(decisions, messages, strict=True), 1):
        path, row, col, _, _ = message
        prefix = f"i: {path}:{row}:{col} Reflekt decision {ordinal} LITE|{owner}|{owner}|FUNCTION|"
        suffix = "|0||kotlin.Int|false Unsupported risk=true"
        if not (line.startswith(prefix) and line.endswith(suffix)):
            raise ValueError("Unexpected trace operation or location")
        names.append(line[len(prefix):-len(suffix)])
    return names


def source_decisions(log, profile):
    filename = ("Lookup" if profile == "hidden" else PROFILES[profile][0]) + ".kt"
    source = (FIXTURES / filename).read_text().splitlines()
    rows = read_trace(log)
    seen = set()
    for row in rows:
        if row.file != filename or not 1 <= row.line <= len(source) or row.column < 2:
            raise ValueError("Unexpected decision source or position")
        line = source[row.line - 1]
        token = re.match(r"\.(\w+)", line[row.column - 2:])
        if line.lstrip().startswith("import ") or not token or token[1] != row.operation.split("|")[4]:
            raise ValueError("Decision must point at the named call")
        if (row.line, row.column) in seen:
            raise ValueError("Duplicate decision for a single call")
        seen.add((row.line, row.column))
    return rows


def risks(log, profile):
    rows = source_decisions(log, profile)
    # A missing warning is evidence only if the corresponding operation was still analyzed.
    if not set(WARNINGS[profile]) <= {row.operation.split("|")[4] for row in rows}:
        raise ValueError("Missing decision for an expected fallback site")
    if any(row.risk and row.route != "Indexed" for row in rows):
        raise ValueError("Only indexed decisions may report possible JVM fallback")
    messages = diagnostics(log, "REPORT") if "Reflekt REPORT:" in log else []
    sites = Counter((d.source, d.line, d.column, d.operation.split("|")[4]) for d in rows if d.risk)
    if sites != Counter(m[:4] for m in messages) or any(
            m[4] != "indexed operation may require JVM fallback" for m in messages):
        raise ValueError("Fallback warnings and named source decisions disagree")
    return sorted(m[3] for m in messages)


def enum_warnings(log, profile="enums"):
    rows = source_decisions(log, profile)
    messages = diagnostics(log, "REPORT") if "Reflekt REPORT:" in log else []
    sites = set()
    anchors = 0
    for row in rows:
        api, owner, _, _, name, *_ = row.operation.split("|")
        if (api == "KOTLIN" and owner == "kotlin.reflect.KClass" and name == "isFinal"
                and not row.risk and row.route == "Constant"):
            anchors += 1
            continue
        if profile == "foreign":
            expected = api == "LITE" and owner == "kotlinx.reflect.lite.foreign.Shade" and name == "pigment"
        else:
            expected = (api == "KOTLIN" and owner in {
                "kotlin.reflect.KVisibility", "kotlin.reflect.KVariance", "kotlin.reflect.KParameter.Kind",
            } and name in {"ordinal", "name", "entries", "values", "valueOf", "compareTo"})
        if not expected or not row.risk or row.route != "Unsupported":
            raise ValueError("Unexpected enum decision")
        sites.add((row.source, row.line, row.column, name, "unsupported operation requires JVM reflection"))
    if anchors != 1 or len(rows) != len(sites) + 1 or Counter(messages) != Counter(sites):
        raise ValueError("Enum diagnostic and decision sites disagree")
    if profile == "foreign":
        return sorted(m[3] for m in messages)
    return sorted(f"{row}:{col} {name}" for _, row, col, name, _ in messages)


def partition_source():
    # Cross the 96 declarations per provider limit with all three declaration kinds.
    header = "package boundary\nclass First\nclass Last\nval flag = true\n"
    return header + "".join(f"fun entry{i}() = {i}\n" for i in range(97))


def sample(log, expected):
    lines = [line for line in log.splitlines() if not line.startswith("Picked up JAVA_TOOL_OPTIONS:")]
    if (len(lines) != 1 or lines[0].count("|") != expected.count("|")
            or lines[0].partition("|")[0] != expected.partition("|")[0] or not all(lines[0].split("|"))):
        raise SampleError("Missing, malformed or repeated application output")
    return lines[0]


def compile_source(cp, src, dest, log, plugin=None, extra=(), unindexed=False, profile=None, launch=execute):
    args = [*JVM, "-Xmx1536m", "-cp", cp["compiler"], "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
            "-no-stdlib", "-no-reflect", "-jvm-target", "17", "-Xverify-ir=error", "-d", dest]
    if plugin:
        args.append(f"-Xplugin={plugin}")
        flags = ("mode=REPORT", "rewriteReflection=true", "jvmIndex=true", "traceDecisions=true")
        if profile == "related-indexed":
            flags += ("disabledOptimizations=QUERY_SPECIALIZATION",)
        if src.name == "Local.kt":
            flags = ("jvmIndex=false", "portable=true")
        for value in flags:
            args.extend(["-P", "plugin:io.heapy.reflekt:" + value])
        if unindexed:
            args.extend(["-P", "plugin:io.heapy.reflekt:indexIncludes=boundary.Sentinel"])
    paths = [cp["runtime"], cp["dsl"], *extra]
    if src.name == "Lite.kt":
        paths.append(cp["lite"])
        if plugin:
            paths.append(cp["bridge"])
    else:
        paths.insert(0, cp["full"])
    if src.name == "Serializable.kt":
        paths.append(cp["serde"])
        args.append("-Xplugin=" + cp["encoder"])
        if plugin:
            args.append("-Xcompiler-plugin-order=org.jetbrains.kotlinx.serialization>io.heapy.reflekt")
    auxiliary = {"Local.kt": [CATALOG], "OuterArguments.kt": [OUTER]}
    sources = [*auxiliary.get(src.name, []), src]
    return launch([*args, "-classpath", os.pathsep.join(map(str, paths)), *sources], log, 90)


def support(root, name, cp):
    # Only the two partial-index cases need the production fallback adapter.
    if name not in PARTIAL:
        return []
    adapter = root / "adapter"
    if not adapter.exists():
        if compile_source(cp, ADAPTER, adapter, root / "fallback.log"):
            raise ValueError("Could not compile the production fallback")
    if name == "hidden":
        return []
    external = root / "external"
    if compile_source(cp, TOOLS / "Library.kt", external, root / "library.log"):
        raise ValueError("Could not compile the unindexed ancestor")
    return [external]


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
    target = path / "classes"
    logs = {}
    sources = units(name)
    for i, unit in enumerate(sources):
        log = path / (unit + ".log")
        src = FIXTURES / (unit + ".kt")
        if unit == "Parts":
            src = path / src.name
            src.write_text(partition_source())
        status = compile_source(cp, src, target, log, plugin,
                                [target] if i else extra, name in ("hidden", "literals"), name, launch)
        logs[unit] = log.read_text()
        if status:
            return dict(status="compiler_error", exit=status, unit=unit)
    paths = [target, cp["runtime"], cp["dsl"], *extra]
    if caller:
        frozen = controls / name / "caller"
        if not plugin and compile_source(cp, FIXTURES / (caller + ".kt"), frozen, path / "caller.log",
                                         extra=[target], launch=launch):
            raise ValueError("Unmodified binary caller failed to compile")
        paths.insert(0, frozen)
    if plugin and name in PARTIAL:
        paths.extend([controls / "adapter", FALLBACK / "resources"])
    if name == "lite":
        paths.append(cp["lite"])
        if plugin:
            paths.append(cp["bridge"])
    elif not plugin or name in PARTIAL:
        paths.append(cp["full"])
    if name == "serialization":
        paths.append(cp["serde"])
    if plugin:
        providers = sorted(p.relative_to(target).with_suffix("").as_posix().replace("/", ".")
                           for p in target.rglob("ReflektIndex_*.class") if "$" not in p.name)
        if providers:
            service = target / "META-INF/services/io.heapy.reflekt.index.ReflektIndex"
            service.parent.mkdir(parents=True, exist_ok=True)
            service.write_text("".join(p + "\n" for p in providers))
    runtime = path / "application.log"
    status = launch([*JVM, "-Xverify:all", "-Xmx512m", "-cp", os.pathsep.join(map(str, paths)),
                      entrypoint, "plugin" if plugin else "oracle"], runtime, 30)
    if status:
        return dict(status="application_error", exit=status)
    result = observations(name, runtime.read_text(), logs, plugin)
    if result["status"] == "ok":
        result.update(artifact=artifact(target), caller=artifact(frozen) if caller else None)
    return result


def units(name):
    source = PROFILES[name][0]
    return [source, "Lookup"] if name == "hidden" else [source]


def observations(name, runtime, logs, plugin):
    values = {"application": sample(runtime, PROFILES[name][-1])}
    if plugin:
        output = normalize(logs[units(name)[-1]])
        try:
            if name in ENUM_WARNINGS:
                values["REPORT.enums"] = enum_warnings(output, name)
            if name in WARNINGS:
                values["REPORT.fallback"] = risks(output, name)
            if name == "diagnostics":
                values["REPORT.encodedNames"] = wire(output)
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
    if any(row["status"] != "ok" for row in (oracle, control, coverage)):
        raise ValueError(f"{name} control execution failed")
    if oracle.get("values") != expected or oracle.get("caller") != control.get("caller"):
        raise ValueError(f"{name} Full oracle or unmodified caller mismatch")
    if name in ENUM_WARNINGS:
        expected["REPORT.enums"] = ENUM_WARNINGS[name]
    if name == "diagnostics":
        expected["REPORT.encodedNames"] = WIRE
    if name in WARNINGS:
        expected["REPORT.fallback"] = WARNINGS[name]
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
    extra = support(root, name, cp)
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
        if any(case.partition("=")[0] in ("lite", "serialization") for case in args.cases):
            load_adapters(cp, args.adapters)
        if any(case.partition("=")[0] == "js" for case in args.cases):
            libraries = json.loads(args.js_inputs.read_text())
            for v in VERSIONS:
                if set(libraries[v]) != {"js"} or Path(libraries[v]["js"]).name != f"kotlin-stdlib-js-{v}.klib":
                    raise ValueError(f"Wrong JS standard library for {v}")
                cp[v].update(libraries[v])
        plan = build_plan(jar, cp, compiler, work, "full", timeout=None)
        groups = requests(plan, args.cases, args.map_only)
        sources = [Path(__file__).resolve(), ROOT / "integration/compiler_observability.py",
                   *FIXTURES.glob("*.kt"), ADAPTER, SERVICE, OUTER]
        save(out / "audit.json", dict(purpose="reachability-only" if args.map_only else "targeted-no-score",
                                      plan=digest(plan), groups=groups,
                                      generated={"Parts.kt": sha256(partition_source().encode()).hexdigest()}
                                      if "partitions" in groups else {},
                                      sources={str(p.relative_to(ROOT)): file_hash(p) for p in sorted(sources)}))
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
