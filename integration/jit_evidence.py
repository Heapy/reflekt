"""Untimed HotSpot 17 diagnostics for the existing matrix caller. No JMH scores or budget verdicts.

After local fixture publication run python3 integration/jit_evidence.py OUTPUT.
Recompute from the archived JVM logs and driver with the same command plus --replay.
Use --prepared ROOT to inspect an existing matrix=receivers consumer and its build/repo.
For older 256-class fixtures pass --through 256 on both collection and replay.
"""
import argparse
from collections import Counter
import json
import os
from pathlib import Path
import re
import subprocess
from urllib.parse import unquote
from xml.etree import ElementTree as ET

from benchmark import check_dependencies, endpoints, prepare_api
from benchmark_forks import JAVA
from benchmark_inputs import (consumer, fingerprint, inputs, published_inputs, resolved_jars,
                              verified_sizes, verify_inputs)
from matrix_allocations import SOURCES, allocation, batches, settings
from receiver_order import ORDER, RECEIVERS, probe, verify_order

ENGINES = ("reflekt", "reflektLite")
PAIR = "perf.PairRoute invoke (II)I"
CALLER = "perf.Receivers invokePair (Lperf/Receivers$Shared;)I"
INDEX = r"perf\.ReflektIndex_[0-9a-f]+"


def owners(legacy):
    prefix = "io.heapy.reflekt."
    return (prefix + ("" if legacy else "invocation.") + "GeneratedFunction",
            prefix + ("" if legacy else "lite.") + "CallableAdapter")


def decisions(root, engine, count, legacy, *, caller=False):
    """Only follow successful inline edges from a live, non-OSR C2 compilation."""
    method = CALLER if caller else PAIR
    compiled = [x.get("compile_id") for x in root.iter("nmethod")
                if x.get("method") == method and x.get("compiler") == "c2" and x.get("level") == "4"
                and not x.get("compile_kind")]
    if (root.find("hotspot_log_done") is None or not compiled
            or any(x.get("compile_id") == compiled[-1] for x in root.iter("make_not_entrant"))):
        raise ValueError(f"No live C2 compilation of {method}")
    tasks = [x for x in root.iter("task") if x.get("compile_id") == compiled[-1] and x.get("method") == method
             and x.find("task_done[@success='1']") is not None]
    if len(tasks) != 1 or tasks[0].find("parse") is None:
        raise ValueError(f"No unique completed parse for {method} #{compiled[-1]}")
    task = tasks[0]
    classes = {x.get("id"): x.get("name") for x in task.iter("klass")}
    methods = {x.get("id"): classes.get(x.get("holder"), "") + "." + x.get("name") for x in task.iter("method")}
    generated, adapter = owners(legacy)
    api, implementation = (("kotlin.reflect.KCallable.call", generated + ".call") if engine == "reflekt"
                           else ("kotlinx.reflect.lite.KCallable.call", adapter + ".call"))
    misses, sites = [], []
    target = None

    def walk(frame):
        # A predicted concrete target follows the interface call at the same BCI.
        positions = [i for i, x in enumerate(frame) if x.tag == "bc"]
        for pos, end in zip(positions, positions[1:] + [len(frame)]):
            bci = frame[pos].get("bci")
            first = called = accepted = failure = None
            virtual, children = False, []
            for x in frame[pos + 1:end]:
                if x.tag == "call":
                    if first is None:
                        first = x
                    called, accepted, failure = x.get("method"), None, None
                elif x.tag == "inline_fail":
                    failure = x.get("reason")
                    if (methods[called].startswith(("io.heapy.reflekt.", "perf.PairRoute."))
                            or failure == "unloaded signature classes"):
                        misses.append(f"{methods[called]} ({failure})")
                elif x.tag == "inline_success":
                    accepted = called
                elif x.tag == "parse" and x.get("method") == accepted:
                    children.append(x)
                elif (x.tag == "virtual_call" and x.get("bci") == bci and failure == "virtual call"
                      and called == first.get("method") and frame[pos].get("code") == "185"):
                    virtual = True
            if first is not None:
                yield int(bci), first, children, virtual

    def nested(frame):
        for bci, call, children, virtual in walk(frame):
            yield methods[frame.get("method")], bci, call, children, virtual
            for child in children:
                yield from nested(child)

    entry = task.find("parse")
    if caller:
        pairs = [child for _, _, children, _ in walk(entry) for child in children
                 if methods[child.get("method")] == "perf.PairRoute.invoke"]
        if methods[entry.get("method")] != "perf.Receivers.invokePair" or len(pairs) != 1:
            raise ValueError(f"No inlined PairRoute in {CALLER} {misses}")
        entry = pairs[0]
    edges = [(bci, child) for bci, call, children, _ in walk(entry) if methods[call.get("method")] == api
             for child in children if methods[child.get("method")] == implementation]
    if methods[entry.get("method")] != "perf.PairRoute.invoke" or len(edges) != 1:
        raise ValueError(f"No unique inlined {api} -> {implementation} {misses}")
    for owner, bci, call, children, virtual in nested(edges[0][1]):
        body = owner == generated + ".call" if legacy else owner.startswith(generated + ".invoke$")
        if not body or methods[call.get("method")] != "kotlin.jvm.functions.Function1.invoke":
            continue
        receivers = [classes[call.get(key)] for key in ("receiver", "receiver2") if call.get(key)]
        indices = [r.partition("$")[0] for r in receivers]
        hits = [int(call.get(key)) for key in ("receiver_count", "receiver2_count") if call.get(key)]
        total = int(call.get("count"))
        if (call.get("virtual") != "1" or not receivers or len(hits) != len(receivers)
                or len(set(indices)) != len(hits) or min(hits) <= 0
                or any(not re.match(INDEX + r"\$\$Lambda\$", name) for name in receivers)):
            raise ValueError(f"Missing generated receiver profile at {owner}@{bci}")
        if count == 1:
            if (virtual or hits != [total] or len(children) != 1
                    or methods[children[0].get("method")] != receivers[0] + ".invoke"
                    or not any(methods[x.get("method")] == "perf.Handler0.combine"
                               for _, _, _, parsed, _ in nested(children[0]) for x in parsed)):
                raise ValueError(f"No inlined path to Handler0.combine at {owner}@{bci} {misses}")
        elif not virtual or children or len(hits) != 2 or sum(hits) >= total:
            raise ValueError(f"No residual megamorphic call at {owner}@{bci} {misses}")
        target = "virtual" if virtual else "inline"
        sites.append(dict(bci=bci, samples=total, receiverCounts=hits, indices=indices))
    if not sites:
        raise ValueError(f"No body dispatch in {PAIR} {misses}")
    return dict(compileId=int(compiled[-1]), apiBci=edges[0][0], target=target,
                sites=sites, missed=sorted(set(misses)))


def process_log(text, pid, origins, count, profiled=()):
    """Check code sources and complete G1 pause pairs in this JVM, including setup and controls."""
    prefix = f"[{pid}] "
    lines = text.splitlines()
    if any(not x.startswith(prefix) for x in lines):
        raise ValueError("Mismatched JVM process")
    lines = [x[len(prefix):] for x in lines]
    if ("Using G1" not in lines or "Heap" not in lines or not lines[-1].strip().startswith("class space")
            or not any("garbage-first heap" in x for x in lines)):
        raise ValueError("Incomplete G1 log")
    loaded = [(name, unquote(url)) for name, sep, url in (x.partition(" source: file:") for x in lines) if sep]
    # endpoints() constructs every Handler. Only selected routes should open their generated indices.
    indices = {name for name, _ in loaded if re.fullmatch(INDEX, name)}
    selected = indices | {f"perf.Handler{i}" for i in range(count)}
    expected = {**origins, **dict.fromkeys(selected, origins["perf.Receivers"])}
    if (len(indices) != count or set(profiled).difference(indices)
            or sorted((k, v) for k, v in loaded if k in expected) != sorted(expected.items())):
        raise ValueError("Wrong number of active handler indices or code source")
    pauses, pending = [], None
    for x in lines:
        if match := re.match(r"GC\((\d+)\) Pause (\w+)", x):
            phase = match.groups()
            if pending is None and phase not in pauses and "->" not in x:
                pending = phase
            elif pending == phase and "->" in x:
                pauses.append(phase)
                pending = None
            else:
                raise ValueError(f"Inconsistent G1 pause {x}")
    if not pauses or pending is not None:
        raise ValueError("Missing or incomplete G1 pauses")
    return dict(Counter(kind for _, kind in pauses))


def command(engine, count):
    tag = f"{engine}-{count}"
    name = f"invokePair-{count}-1"
    return ([*JAVA[1:], "-XX:ActiveProcessorCount=2", "-Xbatch", "-XX:+UnlockDiagnosticVMOptions",
             "-XX:+LogCompilation", f"-XX:LogFile={tag}.xml", f"-Xlog:gc*,class+load=info:file={tag}.log:pid"],
            ["perf.CallerWork", "jit", "candidate", engine, name, "0", *map(str, batches(name, "standard"))])


def inspect(folder, engine, count, data):
    tag = f"{engine}-{count}"
    flags, main = command(engine, count)
    root = ET.parse(folder / f"{tag}.xml").getroot()
    vm = root.find("vm_arguments")
    release = root.findtext("vm_version/release", "").strip()
    cp = data["paths"][engine]
    if (root.tag != "hotspot_log" or not release.startswith("17.") or vm.findtext("args", "").split() != flags
            or vm.findtext("command", "").split() != main
            or "java.class.path=" + cp not in vm.findtext("properties", "").splitlines()):
        raise ValueError(f"{tag} has different VM, options, workload or classpath")
    jars = data["jars"][engine]
    paths = cp.split(os.pathsep)
    if [Path(p).name for p in paths] != ["caller", *[j["name"] for j in jars]]:
        raise ValueError("Wrong JARs on the diagnostic classpath")
    check_dependencies(engine, verified_sizes(jars, data["published"]), allow_legacy=True)
    legacy = "runtime" in data["published"]
    generated, adapter = owners(legacy)

    def jar(prefix):
        source, = [p for p in paths[1:] if Path(p).name.startswith(prefix)]
        return source

    app = paths[1]
    origins = {"perf.CallerWork": paths[0] + "/", "perf.CallerAllocation": paths[0] + "/",
               "perf.Receivers": app, "perf.PairRoute": app, "kotlin.reflect.KCallable": jar("kotlin-stdlib-"),
               generated: jar("runtime-" if legacy else "reflekt-core-")}
    if engine == "reflektLite":
        origins[adapter] = jar("runtime-" if legacy else "reflekt-lite-")
        origins["kotlinx.reflect.lite.KCallable"] = jar("kotlinx.reflect.lite-")
    row = decisions(root, engine, count, legacy, caller=True)
    direct = decisions(root, engine, count, legacy)
    if [s["bci"] for s in row["sites"]] != [s["bci"] for s in direct["sites"]]:
        raise ValueError(f"Different body call sites in the matrix caller and standalone {PAIR}")
    profiled = [name for r in (row, direct) for site in r["sites"] for name in site["indices"]]
    pauses = process_log((folder / f"{tag}.log").read_text(), root.get("process"), origins, count, profiled)
    expected = [*main[1:6], jars[0]["sha256"]]
    worker = allocation((folder / f"{tag}.mx").read_text(), expected, "standard")
    return dict(engine=engine, classes=count, vm=release, bytesPerOp=worker, processPauses=pauses,
                standalone=direct, **row)


def evidence(folder):
    return {f.name: fingerprint(f) for f in folder.iterdir() if f.suffix in (".xml", ".log", ".mx", ".order")}


def driver_files(folder):
    return [*settings(folder, "cache", "standard")["driver"], fingerprint(ORDER)]


def collect(folder, cases, paths, metadata):
    jars = {engine: resolved_jars(cp) for engine, cp in paths.items()}
    for engine, entries in jars.items():
        check_dependencies(engine, verified_sizes(entries, metadata["published"]), allow_legacy=True)
    driver = folder / "caller"
    subprocess.run(["javac", "--release", "17", "-g:none", "-proc:none", "-cp", paths["reflekt"], "-d", driver,
                    SOURCES / "CallerAllocation.java", SOURCES / "cache/CallerWork.java"], check=True)
    classpaths = {engine: str(driver) + os.pathsep + cp for engine, cp in paths.items()}
    env = {k: v for k, v in os.environ.items() if k not in ("JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", "_JAVA_OPTIONS")}
    for engine, cp in paths.items():
        counts = [n for e, n in cases if e == engine]
        probe(folder, engine, cp, jars[engine], counts, env=env)
    for engine, count in cases:
        flags, main = command(engine, count)
        raw = subprocess.check_output([JAVA[0], *flags, "-cp", classpaths[engine], *main],
                                      text=True, cwd=folder, timeout=180, env=env)
        (folder / f"{engine}-{count}.mx").write_text(raw)
    if any(resolved_jars(cp) != jars[e] for e, cp in paths.items()):
        raise ValueError("Diagnostic classpath changed during collection")
    manifest = dict(**metadata, jars=jars, paths=classpaths, files=evidence(folder), driver=driver_files(folder))
    (folder / "manifest.json").write_text(json.dumps(manifest, indent=2) + "\n")


def replay(folder, cases):
    data = json.loads((folder / "manifest.json").read_text())
    expected = {f"{e}-{n}.{ext}" for e, n in cases for ext in ("xml", "log", "mx")}
    expected.update(f"{e}.order" for e in ENGINES)
    if (set(data["jars"]) != set(ENGINES) or set(data["paths"]) != set(ENGINES)
            or set(data["files"]) != expected or data["files"] != evidence(folder)
            or data["driver"] != driver_files(folder)):
        raise ValueError("Incomplete or changed diagnostic matrix, logs or caller")
    for e in ENGINES:
        verify_order((folder / f"{e}.order").read_text(), data["jars"][e], [n for k, n in cases if k == e])
    rows = [inspect(folder, engine, count, data) for engine, count in cases]
    if len({r["vm"] for r in rows}) != 1:
        raise ValueError("Mixed HotSpot releases")
    return rows


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("folder", type=Path)
    parser.add_argument("--through", type=int, choices=RECEIVERS[1:], default=max(RECEIVERS))
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--prepared", type=Path)
    mode.add_argument("--replay", action="store_true")
    args = parser.parse_args()
    folder = args.folder.resolve()
    cases = [(engine, n) for engine in ENGINES for n in RECEIVERS if n <= args.through]
    if not args.replay:
        folder.mkdir(parents=True)
        if args.prepared:
            build = args.prepared / "integration/api-benchmarks/build"
            cp = {e: (build / e / "classpath.txt").read_text() for e in ENGINES}
            collect(folder, cases, cp, dict(published=published_inputs(args.prepared), prepared=True))
        else:
            info = inputs()
            with consumer("jit-") as project:
                endpoints(project, args.through, pair=True)
                cp = {e: prepare_api(project, e, True, "receivers", folder, published=info["published"])[0]
                      for e in ENGINES}
                collect(folder, cases, cp, info)
            verify_inputs(info)
    rows = replay(folder, cases)
    report = json.dumps(rows, indent=2) + "\n"
    destination = folder / "jit.json"
    if args.replay and destination.read_text() != report:
        raise ValueError("Saved JIT report differs from raw evidence")
    if not args.replay:
        destination.write_text(report)
    print("HotSpot", rows[0]["vm"], "· C2 Receivers.invokePair and PairRoute.invoke · diagnostic only")
    print("G1 pauses cover the whole process including setup, controls and warmup.\n")
    print("Engine | Classes | Inlined call BCI | Body dispatch at BCI | Worker B/op | Process pauses")
    print("---|---:|---:|---|---:|---")
    for row in rows:
        body = ", ".join(str(s["bci"]) for s in row["sites"])
        gc = ", ".join(f"{n} {kind}" for kind, n in row["processPauses"].items())
        print(f"{row['engine']} | {row['classes']} | {row['apiBci']} | {row['target']} {body} | {row['bytesPerOp']:g} | {gc}")


if __name__ == "__main__":
    main()
