"""Mutation pilot for core JVM code and compiler transformations. See mutation/README.md."""
from argparse import ArgumentParser
from collections import Counter
import csv
from dataclasses import dataclass
from hashlib import sha256
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
from tempfile import TemporaryDirectory
import xml.etree.ElementTree as ET

from decision_trace import read_trace
from mode_diagnostics import diagnostics


ROOT = Path(__file__).resolve().parents[1]
BUILD = ROOT / "build"
REPORT = BUILD / "reports/mutation"
FIXTURES = ROOT / "integration/mutation"
CORE = "core/src/main/kotlin/io/heapy/reflekt/"
JAVA = "core/src/main/java/io/heapy/reflekt/"
COMPILER = "compiler/src/commonMain/kotlin/io/heapy/reflekt/plugin/"
VERSIONS = ("2.4.21", "2.5.0")
PIT_TASK = ":reflekt-core:pitMutation"


@dataclass(frozen=True)
class Seed:
    code: str
    path: str
    before: str
    after: str
    test: str
    expected: str = ""
    altered: str = ""
    optimization: str = ""

    def inject(self, project):
        source = project / self.path
        text = source.read_text()
        if self.before == self.after or text.count(self.before) != 1:
            raise ValueError(f"{self.code}: expected exactly one injection point in {self.path}")
        source.write_text(text.replace(self.before, self.after))
        return text.count("\n", 0, text.index(self.before)) + 1


CORE_SEEDS = (
    Seed("invert-modifier", CORE + "invocation/GeneratedFunction.kt",
         "val isSuspend get() = has(FUNCTION_SUSPEND)", "val isSuspend get() = !has(FUNCTION_SUSPEND)",
         "ModifiersTest.visibilitySurvivesEveryCallableFlag"),
    Seed("omit-access", CORE + "invocation/ArgumentBinder.kt",
         "        checkAccess()\n", "",
         "InvocationFailureTest.accessAndArgumentErrorsAreOutsideTheTarget"),
    Seed("omit-nullability", CORE + "types/graph/TypeGraph.kt",
         "if (from.isMarkedNullable && !to.isMarkedNullable) return false", "",
         "TypeRelationsTest.unknownVarianceMustNotBecomeAnIncorrectAnswer"),
    Seed("first-overload", CORE + "selection/MemberResolver.kt",
         "result[key] = if (key in result) null else share(item)",
         "if (key !in result) result[key] = share(item)",
         "MemberLookupTest.onlyCompleteUnambiguousNamesCanSkipEnumerationWithIsolatedAccess"),
)
LOOKUP = Seed("omit-lookup", COMPILER + "analysis/IncrementalLookups.kt",
              "tracker?.record(file.fileEntry.name, Position.NO_POSITION, name, ScopeKind.CLASSIFIER, SAM_LOOKUP_NAME.asString())",
              "", "incrementalQuerySeesAddedProperty", "added,initial", "initial")
ANCESTOR = Seed("omit-ancestor", COMPILER + "analysis/IncrementalLookups.kt",
                "tracker != null && owners.any { it.isFromJava() }", "tracker != null && type.isFromJava()",
                "incrementalQueryFollowsJavaParent",
                "[current, equals, hashCode, toString]/[current, equals, hashCode, toString]/17",
                "[equals, hashCode, previous, toString]/[equals, hashCode, previous, toString]/null")
# Keep constructors untouched. A class-level ABI change would mask the missing member dependency.
INCREMENTAL_EDITS = {
    LOOKUP: ("External", "class External(val initial: Int) { val added get() = 1 }", {"Query.kt"}),
    ANCESTOR: ("Ancestor", "open class Ancestor { fun current() = 17 }", {"Query.kt", "IndexedLeaf.kt"}),
}
COVERAGE = Seed("unsupported-as-fallback", COMPILER + "diagnostics/CoverageReport.kt",
                "val resolution = decision.resolution",
                'val resolution = if (decision.resolution == Resolution.Unsupported) '
                'Resolution.Fallback("reflection rewriting is disabled") else decision.resolution',
                "reportRetainsUnsupportedMethod", "getFirst,Unsupported", "getFirst,Fallback")
OPTIMIZATION_SEEDS = (
    Seed("invert-folded-flag", COMPILER + "optimization/ConstantFolding.kt",
         "Constant.Flag(type.modifierBits() and operation.modifier != 0)",
         "Constant.Flag(type.modifierBits() and operation.modifier == 0)",
         "literalFlagsUseDeclaredModality", "true,false", "false,true", "CONSTANT_FOLDING"),
    Seed("fold-member-case", COMPILER + "optimization/MemberLookupFusion.kt",
         "receiver, constant, read)", "receiver, constant.lowercase(), read)",
         "memberPredicatePreservesCase", "eTag", "etag", "MEMBER_LOOKUP_FUSION"),
    Seed("negate-direct-check", COMPILER + "generation/LiteralCallGenerator.kt",
         "IS_INSTANCE -> irIs(", "IS_INSTANCE -> irNotIs(",
         "directCheckAcceptsOnlyMatchingInstances", "true,false", "false,true", "DIRECT_INVOCATION"),
    Seed("confuse-related-classes", COMPILER + "generation/LiteralCallGenerator.kt",
         "members.lower(this, parent, type, call, query, singleName = singleName)",
         "members.lower(this, parent, type, call, if (query == ClassOperation.NESTED_CLASSES) "
         "ClassOperation.SEALED_SUBCLASSES else query, singleName = singleName)",
         "literalQueryKeepsNestedTypes", "1", "0", "QUERY_SPECIALIZATION"),
    Seed("compact-nested-owner", COMPILER + "optimization/CompactMetadata.kt",
         " && declarations.none { it is IrClass }", "",
         "compactFactsKeepNestedTypes", "1", "0", "COMPACT_METADATA"),
    Seed("widen-shared-signature", COMPILER + "optimization/SharedReferences.kt",
         'classifier == types.intClass -> "I"', 'classifier == types.intClass -> "J"',
         "sharedSignatureEqualsKotlinReference", "true", "false", "SHARED_REFERENCES"),
)
COMPILER_SEEDS = (
    Seed("misrecognize-final", COMPILER + "recognition/ReflectionRecognizer.kt",
         "(property?.name ?: name).asString(),",
         '(property?.name ?: name).asString().let { if (it == "isFinal") "isOpen" else it },',
         "recognitionPreservesClassFlag", "true,false,false", "false,false,false"),
    COVERAGE,
    Seed("swap-arguments", COMPILER + "generation/InvokerGenerator.kt",
         "val input = read(i + offset)",
         "val input = read(if (target is IrConstructor && target.parameters.size == 2) 1 - i else i + offset)",
         "generatedConstructorPreservesSlots", "left,right", "right,left"),
    Seed("double-receiver", COMPILER + "generation/IndexedCallGenerator.kt",
         "arguments[0] = call.arguments[0]\n                arguments[1] = irInt(operation.modifier)",
         "arguments[0] = irBlock(resultType = call.arguments[0]!!.type) {\n"
         "                    +call.arguments[0]!!.deepCopyWithSymbols()\n"
         "                    +call.arguments[0]!!\n"
         "                }\n                arguments[1] = irInt(operation.modifier)",
         "dynamicFlagEvaluatesReceiverOnce", "true,1", "true,2"),
    *OPTIMIZATION_SEEDS,
    LOOKUP,
    ANCESTOR,
)
SEED_GROUPS = {
    "core": CORE_SEEDS,
    "compiler": tuple(seed for seed in COMPILER_SEEDS if not seed.optimization),
    "optimizations": OPTIMIZATION_SEEDS,
}


def project_copy(project):
    # Each mutant owns its Gradle project cache, Kotlin state, generated output and JUnit XML.
    for path in ("settings.gradle.kts", "build.gradle.kts", "gradle.properties"):
        shutil.copy2(ROOT / path, project)
    for path in ("gradle", "shared", "core", "compiler", "runtime", "dsl", "lite", "fallback", "gradle-plugin"):
        shutil.copytree(ROOT / path, project / path, ignore=shutil.ignore_patterns("build", ".gradle", ".kotlin"))


def run(command, log, timeout):
    log.parent.mkdir(parents=True, exist_ok=True)
    with log.open("w") as stream:
        result = subprocess.run(command, cwd=ROOT, timeout=timeout, stdout=stream, stderr=subprocess.STDOUT)
    return result.returncode


def gradle(project, log, *tasks, offline=False, expect_test_failure=False):
    command = [ROOT / "gradlew", "-p", project, "--no-build-cache", "--max-workers=2", "--console=plain"]
    if offline:
        command.append("--offline")
    # One Gradle invocation runs the entire PIT population. Leave 15 minutes
    # of the hour-long job for setup and artifacts. PIT owns per-mutant timeouts.
    timeout = 45 * 60 if PIT_TASK in tasks else 600
    code = run([*command, *tasks], log, timeout)
    if code and not (expect_test_failure and code == 1 and
                     re.findall(r"^> Task (\S+) FAILED$", log.read_text(), re.M) == [":reflekt-core:test"]):
        raise RuntimeError(f"Gradle failed, see {log}")
    return code


def junit_outcome(xml, test, code):
    owner, method = test.split(".")
    suite = ET.parse(xml).getroot()
    cases = suite.findall("testcase")
    if (suite.tag != "testsuite" or len(cases) != 1 or suite.get("tests") != "1" or
            suite.get("errors") != "0" or suite.get("skipped") != "0" or
            cases[0].get("classname") != "io.heapy.reflekt." + owner or cases[0].get("name") != method + "()" or
            cases[0].find("skipped") is not None or cases[0].find("error") is not None):
        raise ValueError(f"Expected exactly {test} in {xml}")
    failures = cases[0].findall("failure")
    if code == 0 and not failures and suite.get("failures") == "0":
        return "survived"
    if (code == 1 and len(failures) == 1 and suite.get("failures") == "1" and
            failures[0].get("type") in ("org.opentest4j.AssertionFailedError", "java.lang.AssertionError") and
            re.search(r"\bat io\.heapy\.reflekt\." + re.escape(test + "(" + owner + ".kt:") + r"[1-9]\d*\)",
                      failures[0].text or "")):
        return "killed"
    raise ValueError(f"Unexpected test failure in {xml}")


def core_trial(project, seed, folder, offline):
    code = gradle(project, folder / "test.log", ":reflekt-core:test", "--tests", "io.heapy.reflekt." + seed.test,
                  offline=offline, expect_test_failure=True)
    xml, = (project / "core/build/test-results/test").glob("TEST-*.xml")
    shutil.copy2(xml, folder)
    return junit_outcome(xml, seed.test, code)


def compiler_outcome(log, code, test, expected, altered):
    lines = [line for line in log.splitlines() if not line.startswith("Picked up JAVA_TOOL_OPTIONS:")]
    if code == 0 and lines == [f"PASS {test} {expected}"]:
        return "survived"
    if (code == 1 and altered and expected != altered and len(lines) == 2 and
            lines[0] == f'Exception in thread "main" java.lang.AssertionError: {test} expected {expected} got {altered}' and
            re.fullmatch(r"\s+at query\.QueryKt\.main\(Query\.kt:[1-9]\d*\)", lines[1])):
        return "killed"
    raise ValueError(f"{test} did not return a valid result: {log[:400]}")


def coverage_route(log):
    """Use a complete, internally consistent REPORT and both Java call sites."""
    rows = [row for row in read_trace(log) if row.operation.startswith("JAVA|")]
    operations = {
        "JAVA|java.lang.Class|java.lang.Class|FUNCTION|getDeclaredMethod|0|kotlin.String,kotlin.Array...|java.lang.reflect.Method|false",
        "JAVA|java.lang.reflect.Method|java.lang.reflect.Method|FUNCTION|getName|0||kotlin.String|false",
    }
    if (len(rows) != len(operations) or {row.operation for row in rows} != operations or
            any(row.file != "Query.kt" or not row.risk or row.route != rows[0].route for row in rows)):
        raise ValueError(f"Unexpected REPORT witnesses: {rows}")
    route = rows[0].route
    reasons = {"Unsupported": "unsupported operation requires JVM reflection",
               "Fallback": "reflection rewriting is disabled"}
    if route not in reasons:
        raise ValueError(f"Unexpected REPORT route: {route}")
    expected = Counter((row.source, row.line, row.column, row.operation.split("|")[4], reasons[route]) for row in rows)
    sites = Counter(site for site in diagnostics(log, "REPORT") if site[3] in ("getDeclaredMethod", "getName"))
    if sites != expected:
        raise ValueError(f"Unexpected REPORT diagnostics: {sites}, expected {expected}")
    return route


def check_incremental(report, outcome, seed=LOOKUP):
    source, _, dependents = INCREMENTAL_EDITS[seed]
    changed = set(re.findall(r"^    src/main/kotlin/([^ \n]+\.kt)(?: <-.*)?$", report, re.M))
    expected = {source + ".kt"}
    if outcome == "survived":
        expected.update(dependents)
        for name in dependents:
            if f"    src/main/kotlin/{name} <- dirty member sample.{source}#<SAM-CONSTRUCTOR>" not in report.splitlines():
                raise ValueError(f"{name} must depend on sample.{source} through the SAM lookup")
    if ("Non-incremental compilation" in report or "Incremental compilation completed" not in report or
            changed != expected):
        raise ValueError(f"Expected an incremental rebuild of {sorted(expected)}, saw {sorted(changed)}")


def consumer_trial(project, jar, folder, version, tests, offline, repository):
    consumer = project / version
    shutil.copytree(FIXTURES / "consumer", consumer)
    shutil.copy2(ROOT / "integration/gradle.properties", consumer)
    props = (f"-Pcompiler={version}", f"-PmutationJar={jar}", f"-PfixtureRepository={repository}",
             "-Pkotlin.incremental=true")

    def compile_step(tag, *tasks):
        log = folder / f"{tag}.log"
        gradle(consumer, log, "--info", *props, *tasks, "mutationClasspath", offline=offline)
        if f"Mutation compiler kotlinCompilerPluginClasspathMain {jar}" not in log.read_text().splitlines():
            raise RuntimeError(f"No isolated compiler on the plugin classpath, see {log}")
        classpath = (consumer / "build/runtime.txt").read_text().strip()
        if any(Path(p).name.startswith(("kotlin-reflect-", "reflekt-fallback-")) for p in classpath.split(os.pathsep)):
            raise RuntimeError("The mutation consumer must run without Full")
        return classpath

    def probe(classpath, test, expected, altered="", tag=""):
        log = folder / f"{test}{tag}.log"
        extra = [coverage_route((folder / "initial.log").read_text())] if test == COVERAGE.test else []
        code = run(["java", "-Xverify:all", "-cp", classpath, "query.QueryKt", test, expected, *extra], log, timeout=60)
        return compiler_outcome(log.read_text(), code, test, expected, altered)

    initial = compile_step("initial")
    results = {}
    for seed in tests:
        if seed not in INCREMENTAL_EDITS:
            result = probe(initial, seed.test, seed.expected, seed.altered)
            if result == "killed" and seed.optimization:
                disabled = compile_step("disabled", "clean", "-PdisabledPass=" + seed.optimization)
                probe(disabled, seed.test, seed.expected, tag="-disabled")
            results[seed.code] = result
            continue
        probe(initial, seed.test, seed.altered, tag="-initial")
        name, edit, _ = INCREMENTAL_EDITS[seed]
        source = consumer / "src/main/kotlin" / (name + ".kt")
        source.write_text(f"package sample\n\n{edit}\n")
        reports = consumer / "build/reports/kotlin-build"
        previous = set(reports.glob("*.txt"))
        changed = compile_step(seed.code + "-changed")
        report, = set(reports.glob("*.txt")) - previous
        shutil.copy2(report, folder / (seed.code + "-incremental.txt"))
        result = probe(changed, seed.test, seed.expected, seed.altered)
        check_incremental(report.read_text(), result, seed)
        probe(compile_step(seed.code + "-clean", "clean"), seed.test, seed.expected, tag="-clean")
        results[seed.code] = result
    return results


def compiler_trial(project, tests, folder, versions, offline, repository):
    gradle(project, folder / "compiler.log", ":reflekt-compiler:k250Jar", offline=offline)
    jar, = (project / "compiler/build/libs").glob("reflekt-compiler-k250-*.jar")
    return {version: consumer_trial(project, jar, folder / version, version, tests, offline, repository)
            for version in versions}


def verify_controls(project, folder, versions, offline):
    selectors = [arg for seed in CORE_SEEDS for arg in ("--tests", "io.heapy.reflekt." + seed.test)]
    local = [f":reflekt-{module}:publishAllPublicationsToFixtureRepository"
             for module in ("gradle-plugin", "core", "runtime")]
    gradle(project, folder / "test.log", ":reflekt-core:test", *selectors, *local, offline=offline)
    for seed in CORE_SEEDS:
        owner = seed.test.split(".")[0]
        xml = project / f"core/build/test-results/test/TEST-io.heapy.reflekt.{owner}.xml"
        if not xml.is_file():
            raise ValueError(f"No test report for {seed.code} control {seed.test}: {xml}")
        shutil.copy2(xml, folder)
        junit_outcome(xml, seed.test, 0)
    repository = project / "build/repo"
    controls = compiler_trial(project, COMPILER_SEEDS, folder, versions, offline, repository)
    if any(control != {seed.code: "survived" for seed in COMPILER_SEEDS} for control in controls.values()):
        raise RuntimeError(f"Unmutated consumers failed: {controls}")
    return repository


def seeded_rows(work, folder, versions, offline, selection):
    control = work / "control"
    control.mkdir()
    project_copy(control)
    repository = verify_controls(control, folder / "control", versions, offline)
    rows = []
    for seed in selection:
        project = work / seed.code
        project.mkdir()
        project_copy(project)
        line = seed.inject(project)
        evidence = folder / seed.code
        try:
            if seed in CORE_SEEDS:
                results = {"core": core_trial(project, seed, evidence, offline)}
            else:
                trials = compiler_trial(project, [seed], evidence, versions, offline, repository)
                results = {version: trials[version][seed.code] for version in versions}
            status = "killed" if set(results.values()) == {"killed"} else "survived"
        except subprocess.TimeoutExpired as failure:
            status, results = "timed_out", {"error": str(failure)}
        except (ValueError, RuntimeError, OSError, ET.ParseError) as failure:
            status, results = "error", {"error": str(failure)}
        rows.append(dict(id=seed.code, path=seed.path, line=line, test=seed.test, status=status,
                         detail=results, before=seed.before, after=seed.after,
                         expected=seed.expected, altered=seed.altered, optimization=seed.optimization))
        print(f"{seed.code} {status} {results}", flush=True)
    return rows


PIT_STATUS = {"KILLED": "killed", "SURVIVED": "survived", "NO_COVERAGE": "uncovered", "TIMED_OUT": "timed_out",
              "NON_VIABLE": "error", "RUN_ERROR": "error", "MEMORY_ERROR": "error"}


def call_sites(debug, name):
    """Map Kotlin inline bytecode lines to call sites in the enclosing source file."""
    if "*S KotlinDebug\n" not in debug:
        raise ValueError(f"No KotlinDebug stratum for {name}")
    data = debug.split("*S KotlinDebug\n", 1)[-1].split("*E", 1)[0].replace("\n  ", "\n")
    files, lines = data.split("*L\n")
    if f"+ 1 {name}\n" not in files:
        raise ValueError(f"No KotlinDebug stratum for {name}")
    result = {}
    for line in lines.strip().splitlines():
        match = re.fullmatch(r"(\d+)#1(?:,(\d+))?:(\d+)(?:,(\d+))?", line.strip())
        if not match:
            raise ValueError(f"Unrecognized KotlinDebug mapping for {name}: {line}")
        source, count, bytecode, width = (int(value or 1) for value in match.groups())
        for offset in range(count * width):
            number = source + offset // width
            if result.setdefault(bytecode + offset, number) != number:
                raise ValueError(f"Ambiguous source mapping for {name}:{bytecode + offset}")
    return result


def inline_source(debug, name, owner):
    if "$$inlined$" not in owner or "*S KotlinDebug\n" in debug:
        return name, call_sites(debug, name)
    # A crossinline body inside an anonymous class has a two-file Kotlin SMAP.
    # The class reports the helper's file. Its second range is the caller's code.
    data = debug.replace("\n  ", "\n")
    match = re.search(
        rf"SourceDebugExtension:\nSMAP\n{re.escape(name)}\nKotlin\n\*S Kotlin\n\*F\n"
        rf"\+ 1 {re.escape(name)}\n[\w/$-]+\n\+ 2 ([\w-]+\.kt)\n([\w/$-]+)\n"
        r"\*L\n1#1,(\d+):1\n(\d+)#2(?:,(\d+))?:(\d+)\n\*E(?:\n|$)", data)
    if not match:
        raise ValueError(f"Unrecognized inlined class mapping for {owner}")
    caller, enclosing, end, source, count, bytecode = match.groups()
    if not owner.startswith(enclosing + "$") or int(bytecode) != int(end) + 1:
        raise ValueError(f"Inconsistent inlined class mapping for {owner}")
    return caller, {int(bytecode) + i: int(source) + i for i in range(int(count or 1))}


def source_index(root):
    root = root.resolve()
    sources = {}
    for base, pattern in (("core/src/main/kotlin", "*.kt"), ("shared", "*.kt"), ("core/src/main/java", "*.java")):
        for path in (root / base).rglob(pattern):
            key = path.relative_to(root / base).as_posix()
            if key in sources or not path.resolve().is_relative_to(root / base):
                raise ValueError(f"Invalid source {key}")
            data = path.read_bytes()
            sources[key] = (path.relative_to(root).as_posix(), len(data.splitlines()), sha256(data).hexdigest())
    return sources


def pit_rows(xml, log, root=ROOT):
    # PIT's console treats TIMED_OUT as detected. Only KILLED with a real witness earns credit.
    raw = ET.parse(xml).getroot()
    totals = re.findall(r"^>> Generated (\d+) mutations Killed (\d+) ", log, re.M)
    if (raw.tag != "mutations" or len(totals) != 1 or not len(raw) or len(raw) != int(totals[0][0]) or
            sum(row.get("detected") == "true" for row in raw) != int(totals[0][1])):
        raise ValueError("PIT XML disagrees with the completed run")
    sources = source_index(root)
    classes = root / "core/build/classes"
    debug = {}
    rows = []
    seen = set()
    for row in raw:
        name, owner = row.findtext("sourceFile"), row.findtext("mutatedClass")
        status = PIT_STATUS.get(row.get("status"))
        witness = row.findtext("killingTest")
        ran = int(row.attrib["numberOfTestsRun"])
        if (not status or row.tag != "mutation" or ran < 0 or bool(witness and witness.strip()) != (status == "killed") or
                status in ("killed", "survived") and not ran or status == "uncovered" and ran or
                status != "error" and row.get("detected") != str(status in ("killed", "timed_out")).lower()):
            raise ValueError(f"Inconsistent PIT result in {owner}")
        if not name or not owner or not re.fullmatch(r"io\.heapy\.reflekt\.[\w.$-]+", owner):
            raise ValueError(f"Invalid PIT class {owner}")
        relative = owner.replace(".", "/")
        code = classes / ("java" if name.endswith(".java") else "kotlin") / "main" / (relative + ".class")
        source = relative.rsplit("/", 1)[0] + "/" + name
        if source not in sources or not code.is_file():
            raise ValueError(f"Not a production class and source: {owner}, {name}")
        path, size, digest = sources[source]
        line = raw_line = int(row.findtext("lineNumber"))
        if line > size and name.endswith(".kt"):
            if owner not in debug:
                output = subprocess.run(["javap", "-v", code], check=True, text=True, capture_output=True).stdout
                debug[owner] = inline_source(output, name, relative)
            origin, mapping = debug[owner]
            mapped = relative.rsplit("/", 1)[0] + "/" + origin
            if mapped not in sources:
                raise ValueError(f"Missing inline source {mapped} for {owner}")
            path, size, digest = sources[mapped]
            line = mapping.get(raw_line, 0)
        if not 1 <= line <= size:
            raise ValueError(f"Unmapped bytecode line {owner}:{raw_line}")
        method, descriptor, mutator = (row.findtext(k) for k in ("mutatedMethod", "methodDescription", "mutator"))
        indices = tuple(int(index.text) for index in row.findall("indexes/index"))
        identity = [digest, owner, method, descriptor, mutator, indices]
        key = sha256(json.dumps(identity).encode()).hexdigest()[:20]
        if key in seen or not all(identity) or min(indices) < 0:
            raise ValueError(f"Duplicate or invalid mutation {key}")
        seen.add(key)
        rows.append(dict(id=key, path=path, line=line, bytecode_line=raw_line, owner=owner, method=method,
                         descriptor=descriptor, mutator=mutator, indices=indices, test=witness,
                         detail=row.findtext("description"), status=status, pit_status=row.attrib["status"]))
    return sorted(rows, key=lambda row: (row["path"], row["line"], row["id"]))


def reviewed(rows, decisions):
    by_id = {row["id"]: row for row in rows}
    for decision in decisions:
        row = by_id.get(decision["id"])
        reason = decision.get("reason")
        if not row or row["status"] != "survived" or not isinstance(reason, str) or not reason.strip():
            raise ValueError(f"Invalid, duplicate or stale equivalent decision {decision}")
        row.update(status="equivalent", reason=reason)
    return rows


OUTCOMES = ("killed", "survived", "uncovered", "timed_out", "equivalent", "error")


def score(rows, target=None):
    counts = Counter(row["status"] for row in rows)
    if not counts or counts.keys() - set(OUTCOMES):
        raise ValueError(f"Invalid mutation scope: {counts}")
    denominator = len(rows) - counts["equivalent"]
    return dict(total=len(rows), denominator=denominator, target=target,
                **{name: counts[name] for name in OUTCOMES})


def areas(pit, seeds):
    groups = {}
    if pit:
        for prefix in (CORE, JAVA, "shared/"):
            if not any(r["path"].startswith(prefix) for r in pit):
                raise ValueError(f"No PIT evidence for {prefix}")
        groups["PIT core"] = score(pit, 90)
        groups["PIT types"] = score([r for r in pit if r["path"].startswith(CORE + "types/")], 95)
        groups["PIT binder"] = score([r for r in pit if r["path"] == CORE + "invocation/ArgumentBinder.kt"], 95)
        groups["PIT resolution"] = score([r for r in pit if r["path"].startswith(
            (CORE + "resolution/", CORE + "selection/", JAVA + "resolution/"))], 90)
    if seeds:
        core = [r for r in seeds if not r["path"].startswith(COMPILER)]
        compiler = [r for r in seeds if r["path"].startswith(COMPILER)]
        if core:
            groups["Seeded core"] = score(core)
        if compiler:
            groups["Seeded compiler"] = score(compiler)
    return groups


def report(folder, pit, seeds):
    rows = pit + seeds
    counts = areas(pit, seeds)
    if not counts or len({row["id"] for row in rows}) != len(rows):
        raise ValueError("Missing or duplicate mutations")
    (folder / "mutants.json").write_text(json.dumps(rows, indent=2) + "\n")
    (folder / "summary.json").write_text(json.dumps(counts, indent=2) + "\n")
    with (folder / "unresolved.tsv").open("w", newline="") as stream:
        writer = csv.writer(stream, delimiter="\t")
        writer.writerow(["status", "id", "location", "owner", "method", "detail", "reason"])
        for row in rows:
            if row["status"] != "killed":
                writer.writerow([row["status"], row["id"], f"{row['path']}:{row['line']}",
                                 row.get("owner"), row.get("method", row["test"]), row["detail"], row.get("reason")])
    lines = ["# Reflekt mutation testing", "",
             "Only reviewed equivalents leave the denominator. PIT scopes overlap. Seeded defects are separate.",
             "PIT targets show required kills over applicable mutations. Scores are rounded for display.",
             "Compiler seeds measure the selected defects. Full compiler mutation coverage is unmeasured by this suite.", "",
             "| Scope | Killed | Survived | Uncovered | Timed out | Equivalent | Error | Score | Target | Verdict |",
             "|---|---:|---:|---:|---:|---:|---:|---:|---:|---|"]
    failed = False
    for group, values in counts.items():
        n = values["denominator"]
        rate = f"{values['killed'] / n:.1%}" if n else "n/a"
        threshold = values["target"]
        target = "All" if threshold is None else f"{threshold}%"
        if threshold is not None and n:
            target += f" ({(threshold * n + 99) // 100}/{n})"
        if values["error"]:
            verdict = "Error"
        elif not n:
            verdict = "No applicable mutants"
        elif threshold is None:
            verdict = "Pass" if values["killed"] == values["total"] else "Missed seed"
        else:
            verdict = "Pass" if 100 * values["killed"] >= threshold * n else "Below target"
        failed |= verdict != "Pass"
        cells = " | ".join(str(values[key]) for key in OUTCOMES)
        lines.append(f"| {group} | {cells} | {rate} | {target} | {verdict} |")
    for row in seeds:
        lines.append(f"\n- {row['id']}  {row['status']}  {row['test']}  {row['path']}:{row['line']}")
    text = "\n".join(lines) + "\n"
    (folder / "summary.md").write_text(text)
    print(text)
    return int(failed)


def main():
    parser = ArgumentParser(description=__doc__)
    parser.add_argument("--suite", choices=("all", "pit", "seeded"), default="all")
    parser.add_argument("--group", choices=tuple(SEED_GROUPS), help="Run one independent seeded group")
    parser.add_argument("--offline", action="store_true")
    args = parser.parse_args()
    if args.group and args.suite != "seeded":
        parser.error("--group requires --suite seeded")
    folder = REPORT / (f"seeded-{args.group}" if args.group else args.suite)
    if folder.resolve() != folder:
        raise ValueError(f"Refusing a linked output directory {folder}")
    if folder.exists():
        shutil.rmtree(folder)
    folder.mkdir(parents=True)
    pit, seeds = [], []
    with TemporaryDirectory(prefix="mutation-", dir=BUILD) as temp:
        work = Path(temp)
        if args.suite != "seeded":
            project = work / "pit"
            project.mkdir()
            project_copy(project)
            log = folder / "pit.log"
            gradle(project, log, "-Preflekt.pit", PIT_TASK, offline=args.offline)
            xml = shutil.copy2(project / "build/reports/mutation/pit/mutations.xml", folder)
            pit = pit_rows(xml, log.read_text(), project)
            reviewed(pit, json.loads((FIXTURES / "equivalent.json").read_text()))
        if args.suite != "pit":
            selection = SEED_GROUPS[args.group] if args.group else (*CORE_SEEDS, *COMPILER_SEEDS)
            seeds = seeded_rows(work, folder, VERSIONS, args.offline, selection)
    return report(folder, pit, seeds)


if __name__ == "__main__":
    raise SystemExit(main())
