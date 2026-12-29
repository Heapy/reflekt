"""Verify packaged STRICT and REPORT consumers against the published fixture binaries."""
import argparse
import json
from pathlib import Path
import shutil
import subprocess
import tempfile

from golden import verify_golden
from hot_allocations import PROFILES, check_driver, compile_driver, markdown
from classfiles import JAVA, ROOT, TOOLS, Report, generated, inspect, prepare_verifier, settings

VERSIONS = ("2.4.21", "2.5.0")
MODULES = ("core", "runtime", "lite", "dsl", "fallback")
FRAMES = {
    "strict": dict(classes=25, syntheticClasses=19, syntheticMethods=9, generatedClasses=18, bootstrapHandles=50),
    "report": dict(classes=41, syntheticClasses=33, syntheticMethods=19, generatedClasses=33, bootstrapHandles=78),
}
FIXTURES = {"strict": ("Static",), "report": ("Static", "Dynamic")}
SYNTHETIC = {"Static.kt": dict(index=16, fixture=3), "Dynamic.kt": dict(index=14, fixture=0)}
REFLECTION = ("java/lang/reflect/", "java/lang/Class", "java/lang/invoke/MethodHandle",
              "kotlin/reflect/", "kotlinx/reflect/lite/", "kotlin/jvm/internal/Reflection",
              "sun/reflect/", "jdk/internal/reflect/")


def strict_calls(report: Report):
    allowed = {line for line in (TOOLS / "strict.allow").read_text().splitlines() if line and not line.startswith("#")}
    seen = set()
    for kind in ("CALL", "HANDLE"):
        for caller, _, owner, name, desc in report.entries(kind):
            if owner.startswith(REFLECTION):
                target = f"{owner}.{name}{desc}"
                if target not in allowed:
                    raise ValueError(f"Unexpected STRICT {kind} in {caller}: {target}")
                seen.add(target)
    if seen != allowed:
        raise ValueError(f"Stale STRICT exceptions: {sorted(allowed - seen)}")


def scalar_bodies(report: Report, suffix: str, arity: int, count: int):
    # The scanner emits the bootstrap and its implementation handle immediately after the INDY row.
    positions = [i for i, row in enumerate(report.rows) if row[0] == "INDY" and row[2] == "invoke" + suffix]
    if len(positions) != count or any(i + 2 >= len(report.rows) for i in positions):
        raise ValueError(f"Expected {count} {suffix} factories with two handles each, got {positions}")
    descriptor = "(" + "Ljava/lang/Object;" * arity + ")Ljava/lang/Object;"
    bodies = []
    for i in positions:
        (_, site, _, factory), bootstrap, target = report.rows[i:i + 3]
        owner = site.split(".", 1)[0]
        if (factory != f"()Lio/heapy/reflekt/invocation/{suffix}Invoker;"
                or bootstrap[:5] != ("HANDLE", site, "6", "java/lang/invoke/LambdaMetafactory", "metafactory")
                or target[:4] != ("HANDLE", site, "6", owner) or target[-1] != descriptor):
            raise ValueError(f"Invalid {suffix} factory at {site}")
        bodies.append(f"{owner}.{target[4]}{descriptor}")
    return bodies


def pair_body(report: Report):
    body, = scalar_bodies(report, "Pair", 2, 1)
    calls = [(opcode, desc) for origin, opcode, receiver, name, desc in report.entries("CALL")
             if origin == body and receiver == "golden/Target" and name == "plus"]
    if calls != [("INVOKEVIRTUAL", "(I)I")] or any(origin == body for origin, *_ in report.entries("ALLOC")):
        raise ValueError(f"Expected a single scalar call to Target.plus in {body}")


def triple_bodies(report: Report):
    expected = {
        ("INVOKESTATIC", "findAndInvoke", "(Lkotlin/reflect/KClass;Lgolden/Target;I)I"),
        ("INVOKESTATIC", "liteInvoke", "(Lkotlinx/reflect/lite/KClass;Lgolden/Target;I)I"),
    }
    for body in scalar_bodies(report, "Triple", 3, 2):
        calls = [(opcode, name, desc) for origin, opcode, receiver, name, desc in report.entries("CALL")
                 if origin == body and receiver == "golden/DynamicKt"]
        if len(calls) != 1 or calls[0] not in expected:
            raise ValueError(f"Unexpected three-slot target in {body}: {calls}")
        expected.remove(calls[0])
        for origin, opcode, owner in report.entries("ALLOC"):
            if origin == body and (opcode, owner) != ("NEW", "java/lang/IllegalArgumentException"):
                raise ValueError(f"Unexpected allocation in {body}: {opcode} {owner}")


def synthetic_inventory(report: Report, mode: str):
    owners = {owner for owner, flags, _ in report.entries("CLASS") if int(flags) & 0x1000}
    sources = report.entries("SOURCE")
    if len(owners) != len(sources) or owners != {owner for owner, _ in sources}:
        raise ValueError("Missing or repeated source for a synthetic class")
    counts = {}
    for owner, source in sources:
        totals = counts.setdefault(source, dict(index=0, fixture=0))
        totals["index" if generated(owner) else "fixture"] += 1
    expected = {name + ".kt": SYNTHETIC[name + ".kt"] for name in FIXTURES[mode]}
    if counts != expected:
        raise ValueError(f"Unexpected synthetic classes by source in {mode}: {counts}")
    return counts


def static_guards(report: Report):
    # Typed references accept erased slots. Their static owner must be ready before a slot is rejected.
    owner = "golden/DynamicKt"
    entry, accessor = "$reflekt$initialize", "access$$reflekt$initialize"
    calls = report.entries("CALL")
    link = [(origin, opcode, desc) for origin, opcode, target, name, desc in calls
            if (target, name) == (owner, entry)]
    if link != [(f"{owner}.{accessor}()V", "INVOKESTATIC", "()V")]:
        raise ValueError(f"Incorrect file initialization bridge: {link}")
    guarded = []
    for site, opcode, target, name, desc in calls:
        if (target, name) != (owner, accessor):
            continue
        events = [row for row in report.rows if row[1] == site and row[0] != "SIGNATURE"]
        if (not generated(site.partition(".")[0]) or ".invoke(" not in site or
                events[0] != ("CALL", site, "INVOKESTATIC", owner, accessor, "()V")):
            raise ValueError(f"Late or indirect initialization in {site}")
        targets = [row[4] for row in events[1:] if row[0] == "CALL" and row[2:4] == ("INVOKESTATIC", owner)]
        if len(targets) != 1:
            raise ValueError(f"Invalid target after initialization in {site}")
        guarded.extend(targets)
    if sorted(guarded) != ["findAndConstruct", "findAndInvoke", "liteInvoke", "liteType", "literalCall"]:
        raise ValueError(f"Unexpected initialization guards: {guarded}")


def structure(report: Report, mode: str):
    summary = dict(report.summary(), bootstrapHandles=len(report.entries("HANDLE")))
    if summary != FRAMES[mode]:
        raise ValueError(f"Review the {mode} generated shape: {summary}")
    signatures = set(report.entries("SIGNATURE"))
    required = {
        ("golden/Generic", "<T:Ljava/lang/Object;>Ljava/lang/Object;"),
        ("golden/Generic.<init>(Ljava/lang/Object;)V", "(TT;)V"),
        ("golden/Generic.getEntry()Ljava/lang/Object;", "()TT;"),
    }
    if required - signatures or not any(
            row[:3] == ("golden/Generic", "entry", "Ljava/lang/Object;") and row[-1] == "TT;"
            for row in report.entries("FIELD")):
        raise ValueError(f"Missing generic field or signatures: {required - signatures}")
    methods = {row[:3] for row in report.entries("METHOD")}
    providers = {owner for owner, *_ in report.entries("CLASS") if owner.startswith("golden/ReflektIndex_")
                 and "$" not in owner}
    if not providers:
        raise ValueError("No generated providers")
    for owner in providers:
        if (owner, "register", "(Lio/heapy/reflekt/index/IndexSink;)V") not in methods:
            raise ValueError(f"Missing registration method in {owner}")
    lambdas = 0
    for site, tag, owner, name, desc in report.entries("HANDLE"):
        if tag != "6":  # H_INVOKESTATIC
            raise ValueError(f"Unexpected handle kind {tag} in {site}")
        if owner == "java/lang/invoke/LambdaMetafactory" and name == "metafactory":
            lambdas += 1
        elif owner not in providers or (owner, name, desc) not in methods:
            raise ValueError(f"Unresolved generated handle at {site}: {owner}.{name}{desc}")
    if not lambdas or lambdas != len(report.entries("INDY")) or lambdas * 2 != summary["bootstrapHandles"]:
        raise ValueError("Expected one bootstrap and one generated target per lambda")
    pair_body(report)
    if mode == "report":
        triple_bodies(report)
        static_guards(report)
    return {**summary, **report.limits(), "syntheticBySource": synthetic_inventory(report, mode)}


# Static allocation and boxing sites are independent of JIT escape analysis.
ARRAY_CALL = ("ANEWARRAY java/lang/Object", "BOX java/lang/Integer.valueOf(I)Ljava/lang/Integer;")
HOT = {
    "golden/StaticKt.literalFlag()Z": (),
    "golden/StaticKt.liteFlag()Z": (),
    "golden/StaticKt.literalProperty(I)Ljava/lang/String;": (),
    "golden/DynamicKt.findAndConstruct(Lkotlin/reflect/KClass;I)Lgolden/Target;": ARRAY_CALL,
    "golden/DynamicKt.findAndInvoke(Lkotlin/reflect/KClass;Lgolden/Target;I)I": ARRAY_CALL,
    "golden/DynamicKt.liteInvoke(Lkotlinx/reflect/lite/KClass;Lgolden/Target;I)I": ARRAY_CALL,
}


def allocations(report: Report, mode: str):
    methods = {f"{owner}.{name}{desc}" for owner, name, desc, *_ in report.entries("METHOD")}
    checked = {}
    for site, target in HOT.items():
        if mode == "strict" and site.startswith("golden/DynamicKt."):
            continue
        if site not in methods:
            raise ValueError(f"Missing hot path {site}")
        actual = []
        for kind, location, *args in report.rows:
            if location != site:
                continue
            if kind in ("ALLOC", "INDY"):
                actual.append(" ".join(args))
            elif kind == "CALL" and args[2] in ("valueOf", "box-impl"):
                actual.append(f"BOX {args[1]}.{args[2]}{args[3]}")
        if tuple(actual) != target:
            raise ValueError(f"Changed allocation sites in {site}: {target} -> {actual}")
        checked[site] = actual
    return checked


def prepare_project(project):
    settings(project, *FRAMES)
    shutil.copyfile(TOOLS / "consumer.gradle.kts", project / "build.gradle.kts")
    shutil.copytree(TOOLS / "fixtures", project, dirs_exist_ok=True)
    for name in FRAMES:
        (project / name).mkdir()


def verified_artifact(jar, mode, version, out, *, replay=False):
    report = inspect("consumer", jar, save=None if replay else out / f"{mode}.tsv")
    if mode == "strict":
        strict_calls(report)
    summary = structure(report, mode)
    summary["hotPaths"] = allocations(report, mode)
    verify_golden(version, mode, report, (out / f"{mode}.ir").read_text(), (out / "compiler.log").read_text())
    return summary


def verify_project(project, version, out, profile=None):
    prepare_project(project)
    command = [ROOT / "gradlew", "-p", project, f"-Pcompiler={version}", "--console=plain",
               "--no-build-cache", "--info", ":strict:bundle", ":report:bundle", ":runtimeJars", ":jmhJars"]
    log = out / "compiler.log"
    with log.open("w") as stream:
        result = subprocess.run(command, cwd=ROOT, stdout=stream, stderr=subprocess.STDOUT)
    if result.returncode:
        raise RuntimeError(log.read_text()[-8192:])
    runtime = sorted((project / "build/runtime").glob("*.jar"))
    if len(runtime) != len(MODULES) or any(
            not any(jar.name.startswith(f"reflekt-{module}-") for jar in runtime) for module in MODULES):
        raise ValueError(f"Missing runtime artifacts: {runtime}")
    inspect("runtime", *runtime, save=out / "runtime.tsv")
    summaries = {}
    for mode in FRAMES:
        folder = project / mode / "build"
        bundle = folder / "bundle"
        dependencies = [jar.name for jar in bundle.glob("*.jar")]
        forbidden = ("kotlin-reflect-", "reflekt-fallback-", "kotlin-compiler-", "reflekt-compiler-")
        if any(name.startswith(forbidden) for name in dependencies):
            raise ValueError(f"Fallback or compiler on {mode} classpath: {dependencies}")
        dump, = (folder / "ir").glob("*/[0-9]*_BEFORE.JvmUpgradeCallableReferences.ir")
        shutil.copyfile(dump, out / f"{mode}.ir")
        summary = summaries[mode] = verified_artifact(bundle / f"{mode}.jar", mode, version, out)
        driver = (out if profile else project) / "hot" / mode
        compile_driver(driver, bundle, project / "build/jmh", FIXTURES[mode])
        for jar in bundle.glob("*.jar"):
            if jar.read_bytes() != (driver / "classpath" / jar.name).read_bytes():
                raise ValueError(f"Different {jar.name} in the {mode} harness")
        for main in FIXTURES[mode]:
            subprocess.run([JAVA, "-Xverify:all", "-cp", bundle / "*", f"golden.{main}Kt"], check=True)
        print(f"{mode}: {summary['classes']} classes, {summary['syntheticClasses']} synthetic")
    for mode, summary in summaries.items():
        driver = (out if profile else project) / "hot" / mode
        summary["jmh"] = check_driver(driver, mode, version, summary["hotPaths"], profile)
    (out / "summary.json").write_text(json.dumps(summaries, indent=2, sort_keys=True, allow_nan=False) + "\n")
    if profile:
        (out / "summary.md").write_text(markdown(summaries, version, profile))


def replay_hot(out, version, profile):
    recorded = json.loads((out / "summary.json").read_text())
    summaries = {}
    for mode in FRAMES:
        driver = out / "hot" / mode
        jar = driver / "classpath" / f"{mode}.jar"
        row = summaries[mode] = verified_artifact(jar, mode, version, out, replay=True)
        row["jmh"] = check_driver(driver, mode, version, row["hotPaths"], profile, replay=True)
    if summaries != recorded or markdown(summaries, version, profile) != (out / "summary.md").read_text():
        raise ValueError("Archived JMH results disagree with the verified applications or report")


def verify(version, profile=None, replay=None):
    if replay:
        prepare_verifier()
        return replay_hot(replay, version, profile)
    if version not in VERSIONS:
        raise ValueError(f"Unknown Kotlin version {version}")
    out = ROOT / "build" / f"bytecode-{version}"
    if out.exists():
        shutil.rmtree(out)
    out.mkdir(parents=True, exist_ok=True)
    prepare_verifier()
    with tempfile.TemporaryDirectory(prefix="classfiles-", dir=ROOT / "build") as directory:
        verify_project(Path(directory), version, out, profile)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--kotlin", choices=VERSIONS, default=VERSIONS[-1])
    parser.add_argument("--hot-profile", choices=PROFILES, help="Also run JMH GC on the verified JARs")
    parser.add_argument("--replay-hot", type=Path, help="Rescan an archived profile without running JMH")
    args = parser.parse_args()
    if args.replay_hot and not args.hot_profile:
        parser.error("--replay-hot requires the expected --hot-profile")
    verify(args.kotlin, args.hot_profile, args.replay_hot)
