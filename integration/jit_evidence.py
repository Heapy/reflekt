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
TRIPLE = "io.heapy.reflekt.invocation.TripleInvoker"


def owners(legacy):
    prefix = "io.heapy.reflekt."
    return (prefix + ("" if legacy else "invocation.") + "GeneratedFunction",
            prefix + ("" if legacy else "lite.") + "CallableAdapter")


def generations(root, method):
    return [x for x in root.iter("nmethod") if x.get("method") == method and not x.get("compile_kind")]


def instructions(frame):
    starts = [i for i, x in enumerate(frame) if x.tag == "bc"]
    for start, end in zip(starts, starts[1:] + [len(frame)]):
        yield frame[start], frame[start + 1:end]


def matrix_edge(task, entry, methods, root):
    """Distinguish a parsed PairRoute from a direct call left by an explicit C2 refusal."""
    candidates = [(bc, events) for bc, events in instructions(entry)
                  if any(x.tag == "call" and methods.get(x.get("method")) == "perf.PairRoute.invoke" for x in events)]
    if methods.get(entry.get("method")) != "perf.Receivers.invokePair" or len(candidates) != 1:
        raise ValueError(f"No unique PairRoute invocation in {CALLER}")
    bc, events = candidates[0]
    events = [x for x in events if x.tag in {"call", "inline_success", "inline_fail", "parse", "predicted_call",
                                            "direct_call", "virtual_call"}]
    tags = [x.tag for x in events]
    if bc.get("code") != "182" or tags[0] != "call":
        raise ValueError(f"Unexpected PairRoute invocation in {CALLER}")
    key = events[0].get("method")
    if (tags in (["call", "inline_success", "parse"], ["call", "inline_success", "predicted_call", "parse"])
            and events[-1].get("method") == key):
        return events[-1], None

    # A refusal requires an explicit C2 decision and a residual direct call to the exact compiled signature.
    if (tags != ["call", "inline_fail", "predicted_call", "direct_call"]
            or events[1].get("reason") != "already compiled into a big method"):
        raise ValueError(f"Unconfirmed PairRoute inlining decision in {CALLER}")
    call, refusal, predicted, direct = events
    declarations = [x for x in task.iter("method") if x.get("id") == key]
    if len(declarations) != 1:
        raise ValueError("Ambiguous PairRoute method")
    callee = declarations[0]
    bci, samples = bc.get("bci", ""), call.get("count", "")
    integer = callee.get("return")
    latest = generations(root, PAIR)
    if (not re.fullmatch("[0-9]+", bci) or not re.fullmatch("[1-9][0-9]*", samples)
            or call.get("inline") != "1" or "virtual" in call.attrib
            or direct.get("bci") != bci or predicted.get("bci") != bci or predicted.get("klass") != callee.get("holder")
            or not latest or callee.get("compile_id") != latest[-1].get("compile_id")
            or callee.get("compiler") != "c2" or callee.get("level") != "4"
            or not integer or [x.get("name") for x in task.iter("type") if x.get("id") == integer] != ["int"]
            or callee.get("arguments") != f"{integer} {integer}"
            or len(entry.findall("parse_done")) != 1 or entry[-1].tag != "parse_done"
            or list(task.iter("parse")) != [entry] or task.find(".//late_inline") is not None):
        raise ValueError("Incomplete or contradictory evidence of a direct PairRoute call")
    return None, dict(bci=int(bci), reason=refusal.get("reason"), samples=int(samples),
                      calleeCompileId=int(callee.get("compile_id")))


def decisions(root, engine, count, legacy, *, caller=False, dynamic=None):
    """Only follow successful inline edges from the last live, non-OSR C2 compilation."""
    method = CALLER if caller else PAIR
    compiled = generations(root, method)
    latest = compiled[-1] if compiled else None
    version = latest.get("compile_id", "") if compiled else ""
    if (len(root.findall("hotspot_log_done")) != 1 or root[-1].tag != "hotspot_log_done"
            or not version.isdecimal() or latest.get("compiler") != "c2" or latest.get("level") != "4"
            or sum(x.get("compile_id") == version for x in root.iter("nmethod")) != 1
            or any(x.get("compile_id") == version for tag in ("make_not_entrant", "deoptimized")
                   for x in root.iter(tag))):
        raise ValueError(f"No live C2 compilation of {method} #{version}")
    tasks = [x for x in root.iter("task") if x.get("compile_id") == version]
    if (len(tasks) != 1 or tasks[0].get("method") != method or tasks[0].get("compile_kind")
            or tasks[0].find("parse") is None or tasks[0].find("failure") is not None
            or [x.get("success") for x in tasks[0].findall("task_done")] != ["1"]):
        raise ValueError(f"No unique completed parse for {method} #{version}")
    task = tasks[0]
    classes = {x.get("id"): x.get("name") for x in task.iter("klass")}
    declarations = {x.get("id"): x for x in task.iter("method")}
    methods = {i: classes.get(x.get("holder"), "") + "." + x.get("name") for i, x in declarations.items()}
    generated, adapter = owners(legacy)
    api, implementation = (("kotlin.reflect.KCallable.call", generated + ".call") if engine == "reflekt"
                           else ("kotlinx.reflect.lite.KCallable.call", adapter + ".call"))
    misses, sites = [], []
    target = None

    def object_signature(method, arity):
        declaration = declarations[method]
        args = declaration.get("arguments", "").split()
        return (len(args) == arity and
                all(classes.get(i) == "java.lang.Object" for i in [*args, declaration.get("return")]))

    def walk(frame):
        # A predicted concrete target follows the interface call at the same BCI.
        for bc, events in instructions(frame):
            bci = bc.get("bci")
            first = called = accepted = failure = None
            virtual, children = False, []
            for x in events:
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
                      and called == first.get("method") and bc.get("code") == "185"):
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
        entry, refusal = matrix_edge(task, entry, methods, root)
        if refusal:
            return dict(compileId=int(version), apiBci=None, target=None, sites=[], pairRefusal=refusal,
                        missed=[f"perf.PairRoute.invoke ({refusal['reason']})"])
    edges = [(bci, child) for bci, call, children, _ in walk(entry) if methods[call.get("method")] == api
             for child in children if methods[child.get("method")] == implementation]
    if methods[entry.get("method")] != "perf.PairRoute.invoke" or len(edges) != 1:
        raise ValueError(f"No unique inlined {api} -> {implementation} {misses}")
    for owner, bci, call, children, virtual in nested(edges[0][1]):
        body = owner == generated + ".call" if legacy else owner.startswith(generated + ".invoke$")
        if not body:
            continue
        method = call.get("method")
        scalar = not legacy and methods[method] == TRIPLE + ".invokeTriple"
        if not scalar and methods[method] != "kotlin.jvm.functions.Function1.invoke":
            continue
        entry_name, arity = ("invokeTriple", 3) if scalar else ("invoke", 1)
        if not object_signature(method, arity):
            raise ValueError(f"Wrong body signature at {owner}@{bci}")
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
                    or methods[children[0].get("method")] != receivers[0] + "." + entry_name
                    or not object_signature(children[0].get("method"), arity)
                    or not any(methods[x.get("method")] == "perf.Handler0.combine"
                               for _, _, _, parsed, _ in nested(children[0]) for x in parsed)):
                raise ValueError(f"No inlined path to Handler0.combine at {owner}@{bci} {misses}")
        elif not virtual or children or len(hits) != 2 or sum(hits) >= total:
            raise ValueError(f"No residual megamorphic call at {owner}@{bci} {misses}")
        if dynamic is not None:
            dynamic.update(receivers)
        target = "virtual" if virtual else "inline"
        sites.append(dict(bci=bci, samples=total, receiverCounts=hits, indices=indices))
        if scalar:
            sites[-1]["entry"] = entry_name
    if not sites:
        raise ValueError(f"No body dispatch in {PAIR} {misses}")
    return dict(compileId=int(version), apiBci=edges[0][0], target=target,
                sites=sites, missed=sorted(set(misses)))


def process_log(text, pid, origins, count, profiled=(), dynamic=()):
    """Check code sources and complete G1 pause pairs in this JVM, including setup and controls."""
    prefix = f"[{pid}] "
    lines = text.splitlines()
    if not pid or not pid.isdecimal() or any(not x.startswith(prefix) for x in lines):
        raise ValueError("Mismatched JVM process")
    lines = [x[len(prefix):] for x in lines]
    if (lines.count("Using G1") != 1 or lines.count("Heap") != 1 or not lines[-1].strip().startswith("class space")
            or not any("garbage-first heap" in x for x in lines)):
        raise ValueError("Incomplete G1 log")
    loaded = [(name, source) for name, sep, source in (x.partition(" source: ") for x in lines) if sep]
    # endpoints() constructs every Handler. Only selected routes should open their generated indices.
    indices = {name for name, _ in loaded if re.fullmatch(INDEX, name)}
    selected = indices | {f"perf.Handler{i}" for i in range(count)}
    sources = {**origins, **dict.fromkeys(selected, origins["perf.Receivers"])}
    expected = {name: "file:" + path for name, path in sources.items()}
    # A generated hidden lambda has the index as its source, not a file URL.
    expected.update({name: name.partition("$")[0] for name in dynamic})
    if (len(indices) != count or set(profiled).difference(indices)
            or sorted((k, unquote(v)) for k, v in loaded if k in expected) != sorted(expected.items())):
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


def command(engine, count, data=None):
    paired = data is not None and "pair" in data
    run, side = (f"{data['pair']}-{data['revision']}", data["side"]) if paired else ("jit", "candidate")
    tag = f"{engine}-{count}"
    name = f"invokePair-{count}-1"
    flags = [*JAVA[1:], "-XX:ActiveProcessorCount=2"]
    if paired:
        flags.extend(["-XX:+DisableAttachMechanism", "-XX:-EnableDynamicAgentLoading",
                      "-XX:+TieredCompilation", "-XX:TieredStopAtLevel=4"])
    logging = f"-Xlog:gc*,class+load=info:file={tag}.log:pid"
    flags.extend(["-Xbatch", "-XX:+UnlockDiagnosticVMOptions", "-XX:+LogCompilation",
                  f"-XX:LogFile={tag}.xml", logging + (":filecount=0" if paired else "")])
    return flags, ["perf.CallerWork", run, side, engine, name, "0",
                   *map(str, batches(name, "standard"))]


def vm_receipt(root, flags, main, cp):
    def one(path):
        values = root.findall(path)
        if len(values) != 1:
            raise ValueError(f"Expected one HotSpot {path}")
        return values[0]

    def text(path):
        return (one(path).text or "").strip()

    def stamp(path):
        value = one(path).get("stamp", "")
        if not re.fullmatch(r"[0-9]+\.[0-9]{3}", value):
            raise ValueError(f"Invalid HotSpot timestamp in {path}")
        return int(value.replace(".", ""))

    def prop(name):
        values = [line.partition("=")[2] for line in properties if line.startswith(name + "=")]
        if len(values) != 1 or not values[0]:
            raise ValueError(f"Expected one HotSpot property {name}")
        return values[0]

    one("vm_version")
    one("vm_arguments")
    release = text("vm_version/release")
    properties = text("vm_arguments/properties").splitlines()
    pid, start = root.get("process", ""), root.get("time_ms", "")
    if (root.tag != "hotspot_log" or not release.startswith("17.") or prop("java.vm.version") != release
            or prop("java.vm.specification.version") != "17" or prop("java.vm.name") != text("vm_version/name")
            or text("vm_arguments/args").split() != flags or text("vm_arguments/command").split() != main
            or prop("java.class.path") != cp or not re.fullmatch("[1-9][0-9]*", pid)
            or not re.fullmatch("[1-9][0-9]*", start)):
        raise ValueError("Different VM, options, workload, process or classpath")
    done = stamp("hotspot_log_done")
    if (root[-1].tag != "hotspot_log_done" or one("tty")[-1].tag != "tty_done"
            or not stamp("tty/destroy_vm") <= stamp("tty/tty_done") <= done or not done):
        raise ValueError("Missing or out-of-order HotSpot log termination")
    vm = dict(release=release, vendor=prop("java.vm.vendor"), home=prop("java.home"),
              name=prop("java.vm.name"), build=text("vm_version/info"))
    return dict(pid=int(pid), startMillis=int(start), endMillis=int(start) + done, jdk=vm, flags=flags)


def paired_profiles(root, engine, count, legacy, dynamic):
    def locations(record):
        return [(s["bci"], s.get("entry", "invoke")) for s in record["sites"]]

    row = decisions(root, engine, count, legacy, caller=True, dynamic=dynamic)
    direct = decisions(root, engine, count, legacy, dynamic=dynamic)
    if "pairRefusal" not in row and locations(row) != locations(direct):
        raise ValueError(f"Different body call sites in the matrix caller and standalone {PAIR}")
    return row, direct


def inspect(folder, engine, count, data):
    tag = f"{engine}-{count}"
    flags, main = command(engine, count, data)
    root = ET.parse(folder / f"{tag}.xml").getroot()
    cp = data["paths"][engine]
    receipt = vm_receipt(root, flags, main, cp)
    release = receipt["jdk"]["release"]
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
    dynamic = set()
    row, direct = paired_profiles(root, engine, count, legacy, dynamic)
    if any(s.get("entry") == "invokeTriple" for s in direct["sites"]):
        origins[TRIPLE] = origins[generated]
    profiled = [name for r in (row, direct) for site in r["sites"] for name in site["indices"]]
    pauses = process_log((folder / f"{tag}.log").read_text(), root.get("process"), origins, count, profiled, dynamic)
    expected = [*main[1:6], jars[0]["sha256"]]
    worker = allocation((folder / f"{tag}.mx").read_text(), expected, "standard")
    if data.get("pair"):
        for finding, method in ((row, CALLER), (direct, PAIR)):
            finding["generations"] = [dict(id=int(x.get("compile_id")), compiler=x.get("compiler"),
                                            level=x.get("level")) for x in generations(root, method)]
        row["process"] = receipt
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
    env = {k: v for k, v in os.environ.items()
           if k not in ("JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", "_JAVA_OPTIONS", "JDK_JAVAC_OPTIONS", "CLASSPATH")}
    subprocess.run(["javac", "--release", "17", "-g:none", "-proc:none", "-cp", paths["reflekt"], "-d", driver,
                    SOURCES / "CallerAllocation.java", SOURCES / "cache/CallerWork.java"], check=True, env=env)
    classpaths = {engine: str(driver) + os.pathsep + cp for engine, cp in paths.items()}
    for engine, cp in paths.items():
        counts = [n for e, n in cases if e == engine]
        probe(folder, engine, cp, jars[engine], counts, env=env)
    for engine, count in cases:
        flags, main = command(engine, count, metadata)
        raw = subprocess.check_output([JAVA[0], *flags, "-cp", classpaths[engine], *main],
                                      text=True, cwd=folder, timeout=180, env=env)
        (folder / f"{engine}-{count}.mx").write_text(raw)
    if any(resolved_jars(cp) != jars[e] for e, cp in paths.items()):
        raise ValueError("Diagnostic classpath changed during collection")
    manifest = dict(**metadata, jars=jars, paths=classpaths, files=evidence(folder), driver=driver_files(folder))
    (folder / "manifest.json").write_text(json.dumps(manifest, indent=2) + "\n")


def verified_manifest(folder, cases):
    raw = (folder / "manifest.json").read_text()
    data = json.loads(raw)
    if raw != json.dumps(data, indent=2, allow_nan=False) + "\n":
        raise ValueError("Noncanonical or ambiguous JIT manifest")
    expected = {f"{e}-{n}.{ext}" for e, n in cases for ext in ("xml", "log", "mx")}
    expected.update(f"{e}.order" for e in ENGINES)
    if (set(data["jars"]) != set(ENGINES) or set(data["paths"]) != set(ENGINES)
            or set(data["files"]) != expected or data["files"] != evidence(folder)
            or data["driver"] != driver_files(folder)):
        raise ValueError("Incomplete or changed diagnostic matrix, logs or caller")
    for e in ENGINES:
        verify_order((folder / f"{e}.order").read_text(), data["jars"][e], [n for k, n in cases if k == e])
    return data


def replay(folder, cases):
    data = verified_manifest(folder, cases)
    rows = [inspect(folder, engine, count, data) for engine, count in cases]
    if len({r["vm"] for r in rows}) != 1:
        raise ValueError("Mixed HotSpot releases")
    return rows


def pair_status(row):
    refusal = row.get("pairRefusal")
    if refusal:
        return f"not inlined at BCI {refusal['bci']} ({refusal['reason']})"
    return "inlined"


def body_dispatch(row):
    if "pairRefusal" in row:
        return "unavailable"
    return row["target"] + " " + ", ".join(
        f"{s['entry']}@{s['bci']}" if "entry" in s else str(s["bci"]) for s in row["sites"]
    )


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
    print("Engine | Classes | PairRoute | API BCI | Caller body | Standalone body | Worker B/op | Process pauses")
    print("---|---:|---|---:|---|---|---:|---")
    for row in rows:
        api = "unavailable" if "pairRefusal" in row else row["apiBci"]
        gc = ", ".join(f"{n} {kind}" for kind, n in row["processPauses"].items())
        print(f"{row['engine']} | {row['classes']} | {pair_status(row)} | {api} | {body_dispatch(row)} | "
              f"{body_dispatch(row['standalone'])} | {row['bytesPerOp']:g} | {gc}")


if __name__ == "__main__":
    main()
