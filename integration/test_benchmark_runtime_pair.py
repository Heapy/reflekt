from contextlib import redirect_stderr
from io import StringIO
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest
from unittest.mock import patch
from zipfile import ZipFile

from benchmark import API, JAVA, PROFILES
import benchmark_runtime_pair as pairs
from benchmark_inputs import CLASSPATH_PROTOCOL, resolved_jars
from benchmark_misses import install_misses, verify_miss_controls, verify_misses, without_fallback
from benchmark_runtime_pair import collect, prepare, schedule, summarize_pair, validate_entry
from benchmark_workload import dependencies, workload
from compare_budgets import assess_controls, margin, read_run, report
from export_benchmarks import OPERATIONS


def measurement(name, result=10.0):
    return dict(benchmark=name, mode="avgt", forks=1, threads=1, jvmArgs=JAVA[1:], jmhVersion="1.37",
                warmupIterations=1, measurementIterations=1, warmupBatchSize=1, measurementBatchSize=1,
                warmupTime="100 ms", measurementTime="100 ms",
                primaryMetric={"rawData": [[result]], "scoreUnit": "ns/op"},
                secondaryMetrics={"gc.alloc.rate.norm": {"rawData": [[1]], "scoreUnit": "B/op"}})


class RuntimePairTest(unittest.TestCase):
    def setUp(self):
        work = tempfile.TemporaryDirectory()
        self.addCleanup(work.cleanup)
        self.root = Path(work.name)
        self.projects = {key: self.root / key for key in ("before", "after")}
        for folder in self.projects.values():
            folder.mkdir()
            (folder / "settings.gradle.kts").write_text(
                'kotlin("jvm") version providers.gradleProperty("compiler").getOrElse("2.5.0")\n')
            for source in ("main", "dispatch"):
                (folder / f"api-benchmarks/src/{source}/kotlin/perf").mkdir(parents=True)
            self.source(folder).write_text("fun invoke() = 1")

    def source(self, folder):
        return folder / "api-benchmarks/src/main/kotlin/perf/Workload.kt"

    def test_handle_result_requires_success_and_the_right_adapter(self):
        for code, text in ((1, "verified lite"), (0, "verified full"), (0, "verified lite\nextra")):
            with patch.object(pairs.subprocess, "run", return_value=subprocess.CompletedProcess([], code, text, "")):
                with self.assertRaisesRegex(ValueError, "dispatch"):
                    pairs.check_handles("files", "lite", self.root)
                self.assertEqual(text, (self.root / "lite.handles.txt").read_text())

    def test_rounds_balance_every_method_and_control(self):
        for suite in ("api", "dispatch"):
            for phase, rounds in schedule(suite, "standard").items():
                operations = {"firstUse"} if phase == "cold" else OPERATIONS[suite]
                self.assertEqual(120 if phase == "cold" else 4, len(rounds))
                if phase == "cold":
                    for engine in API:
                        self.assertEqual(60, sum(e == engine and first == "before"
                                                 for batch in rounds for e, _, first in batch))
                for i, current in enumerate(rounds):
                    self.assertCountEqual([(e, n) for e, n, _ in current], [(e, n) for e in API for n in operations])
                    for j in range(0, len(current), len(API)):
                        self.assertEqual(1, len({(n, first) for _, n, first in current[j:j + len(API)]}))
                    if i:
                        previous = {(e, n): side for e, n, side in rounds[i - 1]}
                        for engine, name, first in current:
                            self.assertEqual({"before", "after"}, {first, previous[engine, name]})

    def test_startup_protocol_keeps_archived_rounds_replayable(self):
        for suite in ("api", "dispatch"):
            self.assertEqual(21, len(schedule(suite, "standard", 1)["cold"]))
            self.assertEqual(7, len(schedule(suite, "quick")["cold"]))
            with self.assertRaisesRegex(ValueError, "protocol"):
                schedule(suite, "standard", -1)

    def test_standalone_startup_expands_only_the_standard_cold_rounds(self):
        for suite in ("api", "dispatch"):
            legacy = schedule(suite, "standard", 4, selection="startup")
            self.assertEqual("33d0d4ee42f0a2f8f6e402325a59ad32f618f74f3f8f8766ac30b1e0c70e06fd",
                             hashlib.sha256(json.dumps(legacy, sort_keys=True).encode()).hexdigest())
            plan = schedule(suite, "standard", selection="startup")
            self.assertEqual([], plan["warm"])
            self.assertEqual(480, len(plan["cold"]))
            self.assertEqual(legacy["cold"], plan["cold"][:120])
            for i, batch in enumerate(plan["cold"]):
                side = "before" if i % 2 == 0 else "after"
                self.assertCountEqual([[e, "firstUse", side] for e in API], batch)
            self.assertEqual(7, len(schedule(suite, "quick", selection="startup")["cold"]))
            for protocol, selection in ((5, "startup"), (7, "startup"), (6, None), (6, "defaults")):
                with self.assertRaisesRegex(ValueError, "protocol"):
                    schedule(suite, "standard", protocol, selection=selection)

    def test_direct_and_every_dispatch_target_share_revision_order_in_each_fork(self):
        for count in (3, 12):
            with self.subTest(forks=count), patch.dict(PROFILES, standard=(count, *PROFILES["standard"][1:])):
                plan = schedule("dispatch", "standard", 3)
                for engine in API:
                    first = []
                    for row in plan["warm"]:
                        order = {name: side for key, name, side in row if key == engine}
                        self.assertEqual({order["direct"]}, set(order.values()), order)
                        first.append(order["direct"])
                    self.assertEqual(count, len(first))
                    self.assertLessEqual(abs(first.count("before") - first.count("after")), count % 2)

    def test_historical_direct_order_and_unaffected_workloads_replay_unchanged(self):
        current = schedule("dispatch", "standard")
        previous = schedule("dispatch", "standard", 2)
        self.assertEqual(current["cold"], previous["cold"])
        self.assertNotEqual(current["warm"], previous["warm"])
        for old in (1, 2):
            for row in schedule("dispatch", "standard", old)["warm"]:
                order = {name: side for _, name, side in row}
                for name in ("findAndInvoke", "invokeDefault"):
                    self.assertNotEqual(order["direct"], order[name])
        for suite in ("api", "generic", "cache", "misses"):
            self.assertEqual(schedule(suite, "standard", 2), schedule(suite, "standard", 3))
        for selection in ("focus", "lookup", "defaults"):
            self.assertEqual(schedule("dispatch", "standard", 2, selection=selection),
                             schedule("dispatch", "standard", 3, selection=selection))

    def test_cache_pairs_cover_all_receiver_counts_and_threads_in_each_fork(self):
        plan = schedule("cache", "standard")
        self.assertEqual([], plan["cold"])
        self.assertEqual(4, len(plan["warm"]))
        for row in plan["warm"]:
            self.assertCountEqual([(e, n) for e, n, _ in row],
                [(engine, f"invokePair-{count}-{threads}") for count in (1, 32, 256, 1024)
                 for threads in (1, 4, 16) for engine in ("full", "lite", "reflekt", "reflektLite")])

    def historical(self, folder):
        projects = {side: folder / side for side in self.projects}
        for side, root in projects.items():
            shutil.copytree(self.projects[side], root)
            (root / "api-benchmarks/build.gradle.kts").write_text("val lite = false\n")
        for name in ("calls", "callsLite", "callsFull", "receivers", "misses"):
            path = projects["after"] / "api-benchmarks/src" / name / "kotlin/perf"
            path.mkdir(parents=True)
            (path / "Target.kt").write_text(f"class {name}")
        info = {"before": {"revision": "b3aed5fc5fbef38a8e649a47406a275f5816a08d", "published": {"runtime": {}}},
                "after": {"revision": "candidate", "published": {"reflekt-core": {}}}}
        return projects, info

    def test_cumulative_matrix_adds_only_missing_workloads_and_records_provenance(self):
        for suite, variants in (("cache", ["receivers"]), ("generic", ["calls", "callsFull", "callsLite"])):
            with self.subTest(suite=suite):
                projects, info = self.historical(self.root / suite)
                base, head = projects.values()
                original = workload(base, suite)
                target = workload(head, suite)
                self.assertNotEqual(original, target)
                evidence = pairs.install_cumulative(projects, suite, info)
                self.assertEqual(original["sha256"], evidence["original"])
                self.assertEqual(variants, evidence["sourceSets"])
                self.assertEqual(target, workload(base, suite))
                self.assertEqual(target, workload(head, suite))
                self.assertEqual("val lite = false\n", (head / "api-benchmarks/build.gradle.kts").read_text())
                script = (base / "api-benchmarks/build.gradle.kts").read_text()
                self.assertTrue(script.startswith("val lite = false\n"))
                for name in variants:
                    self.assertIn(name, script)
                self.assertFalse((base / "api-benchmarks/src/misses").exists())

    def test_pre_split_matrix_requires_explicit_cumulative_scope(self):
        projects, info = self.historical(self.root / "isolated")
        for suite in ("cache", "generic", "misses"):
            with self.subTest(suite=suite), patch.object(pairs, "prepare_api") as compile_api:
                with self.assertRaisesRegex(ValueError, "--cumulative"):
                    prepare(projects, {}, suite, info)
                compile_api.assert_not_called()
        for additional in ([], ["--lookup"], ["--startup"]):
            command = ["runtime-pair", "--baseline", "base", "--output", "out", "--cumulative", *additional]
            with patch("sys.argv", command), redirect_stderr(StringIO()) as errors, self.assertRaises(SystemExit):
                pairs.main()
            self.assertIn("--cumulative requires", errors.getvalue())

    def test_cumulative_never_overwrites_divergent_or_unknown_baselines(self):
        for problem in ("changed", "present", "missing", "unknown", "layout"):
            projects, info = self.historical(self.root / problem)
            before, after = projects.values()
            if problem == "changed":
                self.source(before).write_text("fun invoke() = 2")
            elif problem == "present":
                (before / "api-benchmarks/src/calls").mkdir()
            elif problem == "missing":
                (after / "api-benchmarks/src/callsLite").rename(after / "detached")
            elif problem == "unknown":
                info["before"]["revision"] = "7098edc4599237222bde93e12f2e5daade248e0d"
            else:
                info["before"]["published"] = {"reflekt-runtime": {}}
            with self.subTest(problem=problem), self.assertRaises(ValueError):
                pairs.install_cumulative(projects, "generic", info)
            self.assertFalse((before / "api-benchmarks/src/callsFull").exists())
            self.assertEqual("val lite = false\n", (before / "api-benchmarks/build.gradle.kts").read_text())

    def test_api_and_dispatch_reject_different_compiled_controls_before_timing(self):
        for suite in ("api", "dispatch"):
            target = pairs.CLASSES[suite].split(".")[-1]
            harness = f"perf/{target}.class"
            workload = "perf/Workload.class" if suite == "api" else "perf/Route.class"
            methods = {f"perf/jmh_generated/{target}_{op}_jmhTest.class" for op in pairs.OPERATIONS[suite]}
            classes = {harness, workload, "perf/FirstUse.class", *methods}

            def compiled(project, engine, **kwargs):
                jar = project / f"{suite}-{engine}.jar"
                with ZipFile(jar, "w") as archive:
                    for name in classes:
                        differs = project == self.projects["after"] and engine == variant and name == edited
                        archive.writestr(name, b"changed" if differs else b"original")
                return str(jar), {"jars": {"kotlin-stdlib-2.5.0.jar": 15, "api-benchmarks.jar": jar.stat().st_size}}

            info = {k: {"published": {}} for k in self.projects}
            folders = {k: v / "out" for k, v in self.projects.items()}
            with patch.object(pairs, "prepare_api", side_effect=compiled):
                variant, edited = "reflekt", workload
                prepare(self.projects, folders, suite, info)
                for variant, edited in (("full", workload), ("lite", workload), ("reflektFull", harness),
                                        ("reflektLite", min(methods)), ("full", "perf/FirstUse.class")):
                    with self.subTest(suite=suite, engine=variant, entry=edited), self.assertRaisesRegex(
                            ValueError, "Different workload"):
                        prepare(self.projects, folders, suite, info)

    def test_only_legacy_workload_can_normalize_the_exact_adapter_check(self):
        def proof(name, body, legacy=True):
            path = self.root / "controls.jar"
            with ZipFile(path, "w") as archive:
                archive.writestr("perf/ApiCalls.class", b"api")
                archive.writestr("perf/FirstUse.class", b"cold")
                for operation in pairs.OPERATIONS["api"]:
                    archive.writestr(f"perf/jmh_generated/ApiCalls_{operation}_jmhTest.class", b"test")
                archive.writestr(name, body)
            return pairs.matrix_bytecode(str(path), "api", "full", legacy=legacy)

        name = "perf/Workload.class"
        old = b"before\x01\x00\x11io.heapy.reflekt.after"
        new = b"before\x01\x00\x16io.heapy.reflekt.lite.after"
        self.assertEqual(proof(name, old), proof(name, new, legacy=False))
        self.assertNotEqual(proof(name, old, legacy=False), proof(name, new, legacy=False))
        self.assertNotEqual(proof(name, old + b"changed"), proof(name, new, legacy=False))
        self.assertNotEqual(proof("perf/Route.class", old), proof("perf/Route.class", new, legacy=False))

    def test_cumulative_pins_harness_and_controls_but_allows_reflekt_lowerings_to_differ(self):
        for suite, target in (("cache", "Receivers"), ("generic", "CallableFeatures"), ("misses", "ClassMisses")):
            harness = f"perf/{target}.class"
            tests = {f"perf/jmh_generated/{target}_{op.partition('-')[0]}_jmhTest.class"
                     for op in pairs.OPERATIONS[suite]}
            classes = {harness, *tests, "perf/ApiKt.class"}
            jar = self.root / "api-benchmarks.jar"

            def proof(engine, *, missing=None, changed=None):
                with ZipFile(jar, "w") as archive:
                    for entry in classes - {missing}:
                        archive.writestr(entry, b"edited" if entry == changed else b"original")
                return pairs.matrix_bytecode(str(jar), suite, engine)

            for engine in pairs.engines(suite):
                with self.subTest(suite=suite, engine=engine):
                    source = proof(engine)
                    for entry in sorted({harness, *tests}):
                        with self.assertRaisesRegex(ValueError, "missing"):
                            proof(engine, missing=entry)
                        self.assertNotEqual(source, proof(engine, changed=entry))
                    self.assertEqual(engine.startswith("reflekt"), source == proof(engine, changed="perf/ApiKt.class"))

    def test_miss_backport_rejects_replacing_existing_sources(self):
        before, _ = self.projects.values()
        source = self.source(before).with_name("Misses.kt")
        source.write_text("fun historical() = 0")
        with self.assertRaisesRegex(ValueError, "overwrite"):
            install_misses(before)
        self.assertEqual("fun historical() = 0", source.read_text())
        self.assertFalse((before / "api-benchmarks/src/main/java/perf/ClassMisses.java").exists())

    def test_cumulative_miss_preparation_checks_real_jars_and_uses_legacy_only_for_baseline(self):
        def preflight(change):
            projects, info = self.historical(self.root / change)
            for record in info.values():
                record["classpathProtocol"] = CLASSPATH_PROTOCOL
            folders = {key: folder / "output" for key, folder in projects.items()}

            def compiled(project, engine, **kwargs):
                path = project / "api-benchmarks/src/main/kotlin/perf/Target.kt"
                self.assertTrue(path.is_file(), path)
                self.assertEqual("class misses", path.read_text())
                self.assertEqual("val lite = false\n", (project / "api-benchmarks/build.gradle.kts").read_text())
                output = project / engine
                output.mkdir()
                application, stdlib = output / "api-benchmarks.jar", output / "kotlin-stdlib-2.5.0.jar"
                altered = project == projects["after"] and engine == "reflektLite"
                with ZipFile(application, "w") as jar:
                    jar.writestr("perf/ClassMisses.class", b"x" if altered and change == "driver" else b"y")
                    for target in ("jdk", "kotlin", "platform"):
                        jar.writestr(f"perf/jmh_generated/ClassMisses_{target}_jmhTest.class", b"test")
                stdlib.write_bytes(b"x" if altered and change == "stdlib" else b"y")
                cp = os.pathsep.join(map(str, (application, stdlib)))
                entries = resolved_jars(cp)
                return cp, dict(classpath=entries, jars={entry["name"]: entry["bytes"] for entry in entries})

            with patch.object(pairs, "prepare_api", side_effect=compiled), patch.object(pairs, "verify_misses") as verify:
                work, _, _ = prepare(projects, folders, "misses", info, cumulative=True)
            self.assertEqual([True] * 4 + [False] * 4, [call.kwargs["legacy"] for call in verify.call_args_list])
            self.assertCountEqual(pairs.engines("misses"), work["cumulative"]["bytecode"])

        preflight("same")
        for change in ("driver", "stdlib"):
            with self.subTest(change=change), self.assertRaisesRegex(ValueError, "Different workload"):
                preflight(change)

    def test_miss_schedule_replays_the_archived_order_and_fork_count(self):
        # Canonical schedule hashes from 7932c621, 6334c4cb, 44aad42d and f260cc83.
        original = "e5bee8413751de36a71cfd51ebc3319ff5f5babc9e79f4f19058e129d0d21ded"
        for protocol, digest in (
            (2, original), (3, original),
            (4, "a5ef3bc83e99f0114da49fc69aefde0d020bf530351e2b02a5a66c7aebd0d518"),
            (5, "f0632bfa2ab3208e630247e5677789910a2eed31294f18ce61d359f55d36b832"),
        ):
            with self.subTest(protocol=protocol):
                plan = schedule("misses", "standard", protocol, selection="misses")
                encoded = json.dumps(plan, sort_keys=True, separators=(",", ":")).encode()
                self.assertEqual(digest, hashlib.sha256(encoded).hexdigest())
        with self.assertRaisesRegex(ValueError, "protocol"):
            schedule("api", "standard", 5)

    def test_miss_pairs_preserve_all_fallback_targets_and_unchanged_controls(self):
        engines = ("full", "reflektFull", "lite", "reflektLite")
        cases = [(engine, f"{target}-{threads}") for target in ("jdk", "kotlin", "platform")
                 for threads in (1, 16) for engine in engines]
        plan = schedule("misses", "standard")
        self.assertEqual([], plan["cold"])
        self.assertEqual(4, len(plan["warm"]))
        for row in plan["warm"]:
            self.assertCountEqual([(e, n) for e, n, _ in row], cases)
        paths = {side: {engine: side + engine for engine in engines} for side in self.projects}
        folders = {side: folder / "misses" for side, folder in self.projects.items()}
        runs = {side: {"revision": side} for side in folders}

        def launch(path, benchmark, target, settings, *, threads):
            entries = [dict(measurement(benchmark), threads=threads)]
            target.write_text(json.dumps(entries))
            return entries

        with patch("benchmark_runtime_pair.run_jmh", side_effect=launch) as jmh:
            collect(paths, folders, runs, "misses", "smoke", "audit")
        self.assertEqual(2 * len(cases), jmh.call_count)
        for run in runs.values():
            self.assertEqual(5, run["startupProtocol"])
        summarize_pair(self.root, "smoke", runs, "misses")
        summary = (self.root / "summary.md").read_text()
        self.assertIn("## jdk, 16 threads", summary)
        self.assertIn("## kotlin, 1 thread", summary)
        self.assertIn("## platform, 16 threads", summary)
        self.assertEqual(6, summary.count("| reflektFull |"))
        self.assertNotIn("Cumulative comparison", summary)
        summarize_pair(self.root, "smoke", runs, "misses", cumulative=True)
        cumulative = (self.root / "summary.md").read_text()
        self.assertIn("Cumulative comparison", cumulative)
        self.assertIn("monolith", cumulative)
        self.assertNotIn("ClassValue", cumulative)
        raw = folders["after"] / "forks/0/reflektFull-jdk-16.json"
        entry, = json.loads(raw.read_text())
        self.assertEqual("perf.ClassMisses.jdk", entry["benchmark"])
        entry["threads"] = 1
        raw.write_text(json.dumps([entry]))
        with self.assertRaisesRegex(ValueError, "JMH settings"):
            summarize_pair(self.root, "smoke", runs, "misses")

    def test_miss_fixture_is_identical_and_hashed_on_both_revisions(self):
        before, after = self.projects.values()
        original = workload(after, "api")
        for project in self.projects.values():
            install_misses(project)
        expected = workload(before, "misses")
        self.assertNotEqual(original, expected)
        self.assertEqual(expected, workload(after, "misses"))
        for path in ("java/perf/ClassMisses.java", "kotlin/perf/Misses.kt"):
            source = after / "api-benchmarks/src/main" / path
            content = source.read_bytes()
            source.write_bytes(content + b"\n")
            self.assertNotEqual(expected, workload(after, "misses"))
            source.write_bytes(content)

    def test_negative_control_removes_only_the_reflekt_provider(self):
        cp = ["app.jar", "reflekt-runtime-2.jar", "/lib/kotlin-reflect-2.jar"]
        provider = "/lib/reflekt-fallback-2.jar"
        self.assertEqual(os.pathsep.join(cp), without_fallback(os.pathsep.join([*cp, provider])))
        for invalid in (cp, [*cp, provider, provider], [*cp[:2], provider]):
            with self.assertRaisesRegex(ValueError, "provider"):
                without_fallback(os.pathsep.join(invalid))

    def test_pre_split_negative_control_keeps_runtime_and_proves_indexed_fallback(self):
        jars = ["app.jar", "runtime-2.jar", "/lib/kotlin-reflect-2.jar"]
        cp = os.pathsep.join(jars)
        expected = os.pathsep.join(jars[:2])
        self.assertEqual(expected, without_fallback(cp, legacy=True))
        for invalid in (jars[1:] + jars[1:], jars[:2], jars[::2], [*jars, "reflekt-fallback-2.jar"]):
            with self.assertRaises(ValueError):
                without_fallback(os.pathsep.join(invalid), legacy=True)

        route = ("perf/MissesKt.constructorCount:\n" * 3 + "class perf.MissesKt\n"
                 "perf/ApiKt.mirror:\nString constructors\n"
                 "io/heapy/reflekt/ClassOperationsKt.indexedClassValue:(Lkotlin/reflect/KClass;Ljava/lang/String;)")
        frames = ('Exception in thread "main" kotlin.jvm.KotlinReflectionNotSupportedError: Missing Full',
                  "at kotlin.jvm.internal.ClassReference.error(ClassReference.kt:89)",
                  "at kotlin.jvm.internal.ClassReference.getConstructors(ClassReference.kt:22)",
                  "at io.heapy.reflekt.ClassOperationsKt.platformClassValue(ClassOperations.kt:141)",
                  "at io.heapy.reflekt.ClassOperationsKt.indexedClassValue(ClassOperations.kt:111)",
                  "at perf.MissesKt.constructorCount(Misses.kt:7)", "at perf.ClassMisses.jdk(ClassMisses.java:14)",
                  "at perf.ClassMisses.main(ClassMisses.java:39)")

        def verify(bytecode=route, absent=None, exit_code=1, legacy=True):
            def invoke(args, **kwargs):
                self.assertEqual([*JAVA, "-cp", expected, "perf.ClassMisses", "reflektFull"], args[:-2])
                self.assertEqual("b3", args[-1])
                stderr = "\n".join(line for line in frames if line != absent).replace(".jdk(", f".{args[-2]}(")
                return subprocess.CompletedProcess(args, exit_code, stderr=stderr)

            with patch("benchmark_misses.subprocess.check_output",
                       side_effect=[bytecode, *["kotlin.reflect.jvm.KClassImpl"] * 3]), \
                    patch("benchmark_misses.subprocess.run", side_effect=invoke) as failure:
                verify_misses(cp, "reflektFull", self.root, legacy=legacy)
                self.assertEqual(["jdk", "kotlin", "platform"], [call.args[0][-2] for call in failure.call_args_list])

        verify()
        for frame in frames:
            with self.subTest(frame=frame), self.assertRaisesRegex(ValueError, "Full fallback"):
                verify(absent=frame)
        with self.assertRaisesRegex(ValueError, "Full fallback"):
            verify(exit_code=0)
        with self.assertRaisesRegex(ValueError, "call sites"):
            verify(legacy=False)
        with self.assertRaisesRegex(ValueError, "call sites"):
            verify(bytecode=route.replace("String constructors", "String members"))

    def test_split_negative_control_requires_the_actual_ordered_provider_failure(self):
        route = ("perf/MissesKt.constructorCount:\n" * 3 + "class perf.MissesKt\n"
                 "perf/ApiKt.mirror:\nClassOperation.CONSTRUCTORS:\nClassOperationsKt.indexedClassValue:")
        jars = ["app.jar", "reflekt-runtime-2.jar", "kotlin-reflect-2.jar", "reflekt-fallback-2.jar"]
        index = "io.heapy.reflekt.index.IndexKt."
        stack = [index + "missingFallback", index + "fallback",
                 "io.heapy.reflekt.runtime.ClassOperationsKt.indexedClassValue", "perf.MissesKt.constructorCount",
                 "perf.ClassMisses.jdk", "perf.ClassMisses.main"]
        error = 'Exception in thread "main" java.lang.UnsupportedOperationException: No Reflekt metadata for this operation.'

        def verify(frames, header=error, exit_code=1):
            def invoke(args, **kwargs):
                self.assertEqual(os.pathsep.join(jars[:-1]), args[args.index("-cp") + 1])
                lines = [header, *(f"\tat {name}(File.kt:7)" for name in frames)]
                message = "\n".join(lines).replace(".jdk(", f".{args[-1]}(")
                return subprocess.CompletedProcess(args, exit_code, stderr=message)

            with patch("benchmark_misses.subprocess.check_output", side_effect=[route, *["kotlin.reflect.jvm.KClassImpl"] * 3]), \
                    patch("benchmark_misses.subprocess.run", side_effect=invoke):
                verify_misses(os.pathsep.join(jars), "reflektFull", self.root)

        for method in ("missingFallback", "getFallback"):
            path = [index + method, *stack[1:]]
            with self.subTest(method=method):
                verify(path)
            for i, frame in enumerate(path):
                with self.subTest(method=method, dropped=frame), self.assertRaisesRegex(ValueError, "Full fallback"):
                    verify(path[:i] + path[i + 1:])
        for path in ([stack[1], stack[0], *stack[2:]], ["fake." + stack[0], *stack[1:]],
                     [*stack, *stack], [index + "getFallback", *stack]):
            with self.subTest(path=path), self.assertRaisesRegex(ValueError, "Full fallback"):
                verify(path)
        with self.assertRaisesRegex(ValueError, "Full fallback"):
            verify(stack, header=error.replace("UnsupportedOperationException", "IllegalStateException"))
        with self.assertRaisesRegex(ValueError, "Full fallback"):
            verify(stack, exit_code=0)

    def test_miss_pairs_allow_only_the_core_jar_to_change(self):
        def paths(changed):
            return {side: [{"name": jar, "sha256": side if jar == changed else "same"}
                           for jar in ("api-benchmarks.jar", "reflekt-core-2.jar", "reflekt-fallback-2.jar")]
                    for side in self.projects}

        verify_miss_controls(paths("reflekt-core-2.jar"))
        for changed in ("api-benchmarks.jar", "reflekt-fallback-2.jar"):
            with self.assertRaisesRegex(ValueError, "workload"):
                verify_miss_controls(paths(changed))

    def test_cache_pair_rejects_relabelled_receiver_counts_and_threads(self):
        name = "perf.Receivers.invokePair"
        sample = dict(measurement(name), params={"count": "1024"}, threads=4)
        validate_entry(sample, name, PROFILES["smoke"], count=1024, threads=4)
        for count, threads in ((1, 4), (1024, 1)):
            with self.assertRaisesRegex(ValueError, "JMH settings"):
                validate_entry(sample, name, PROFILES["smoke"], count=count, threads=threads)

    def test_cache_pairs_preserve_parameters_in_raw_forks_and_each_table(self):
        engines = ("reflekt", "reflektLite", "full", "lite")
        folders = {key: folder / "cache" for key, folder in self.projects.items()}
        app = self.root / "api-benchmarks.jar"
        app.write_bytes(b"fixture")
        jars = resolved_jars(str(app))
        runs = {key: dict(revision=key, suite="cache", classpathProtocol=CLASSPATH_PROTOCOL,
                          artifacts=dict.fromkeys(engines, dict(classpath=jars))) for key in folders}
        paths = {key: dict.fromkeys(engines, str(app)) for key in folders}
        for folder in folders.values():
            folder.mkdir()
        rows = [jars[0]["sha256"]]
        for count in (1, 32, 256, 1024):
            cycle = [f"{i-17} {i} {i} {i}" for i in range(2234, 2234 + count)]
            rows.append(" ".join([str(count), *cycle, *cycle]))

        def launch(path, benchmark, target, settings, *, count, threads):
            result = [dict(measurement(benchmark), threads=threads, params={"count": str(count)})]
            target.write_text(json.dumps(result))
            return result

        with patch("benchmark_runtime_pair.run_jmh", side_effect=launch) as jmh, \
                patch("receiver_order.subprocess.check_output", return_value="\n".join(rows)) as order:
            collect(paths, folders, runs, "cache", "smoke", "audit")
        self.assertEqual(2 * len(engines), order.call_count)
        self.assertEqual({8}, {run["startupProtocol"] for run in runs.values()})
        self.assertEqual(2 * 4 * 3 * len(engines), jmh.call_count)
        summarize_pair(self.root, "smoke", runs, "cache")
        summary = (self.root / "summary.md").read_text()
        self.assertIn("## 1024 receivers, 16 threads", summary)
        self.assertEqual(12, summary.count("| reflektLite |"))
        raw = folders["after"] / "forks/0/full-invokePair-1024-4.json"
        entry, = json.loads(raw.read_text())
        self.assertEqual("1024", entry["params"]["count"])
        self.assertEqual(4, entry["threads"])
        entry["params"]["count"] = "256"
        raw.write_text(json.dumps([entry]))
        with self.assertRaisesRegex(ValueError, "JMH settings"):
            summarize_pair(self.root, "smoke", runs, "cache")

    def test_pre_balance_cache_summary_replays_exactly_three_forks(self):
        folders = {key: folder / "cache" for key, folder in self.projects.items()}
        runs = {key: {"revision": key} for key in folders}
        paths = {key: dict.fromkeys(pairs.engines("cache"), key) for key in folders}

        def launch(path, benchmark, target, settings, *, count, threads):
            entry = dict(measurement(benchmark), threads=threads, params={"count": str(count)},
                         warmupIterations=4, measurementIterations=6, warmupTime="1 s", measurementTime="1 s")
            for block in (entry["primaryMetric"], entry["secondaryMetrics"]["gc.alloc.rate.norm"]):
                block["rawData"] = [[10.0] * 6]
            target.write_text(json.dumps([entry]))
            return [entry]

        with patch("benchmark_runtime_pair.current_protocol", return_value=3):
            collect(paths, folders, runs, "cache", "standard", "audit", runner=launch)
        summarize_pair(self.root, "standard", runs, "cache")
        (folders["after"] / "forks/2/lite-invokePair-256-4.json").unlink()
        with self.assertRaises((ValueError, FileNotFoundError)):
            summarize_pair(self.root, "standard", runs, "cache")

    def test_repeated_regression_checks_balance_twelve_fresh_fork_pairs_and_reject_truncation(self):
        paths = {side: {engine: engine for engine in API} for side in self.projects}
        runs = {side: {"revision": side} for side in self.projects}

        def launch(cp, benchmark, target, settings):
            self.assertEqual((1, 4, 6, "1s", 21), settings)
            item = dict(measurement(benchmark), warmupIterations=4, measurementIterations=6,
                        warmupTime="1 s", measurementTime="1 s")
            delta = 2 if "after" in target.parts else 0
            item["primaryMetric"]["rawData"] = [[10.0 + delta + int(target.parent.name)] * 6]
            item["secondaryMetrics"]["gc.alloc.rate.norm"]["rawData"] = [[16.0] * 6]
            target.write_text(json.dumps([item]))
            return [item]

        for selection, method in (("lookup", "findAndInvoke"), ("defaults", "invokeDefault")):
            for suite in ("api", "dispatch"):
                plan = schedule(suite, "standard", selection=selection)
                self.assertEqual([], plan["cold"])
                self.assertEqual(12, len(plan["warm"]))
                for engine in API:
                    sides = [first for batch in plan["warm"] for e, op, first in batch if e == engine and op == method]
                    self.assertEqual(["before", "after"] * 6, sides)
                folders = {side: root / suite for side, root in self.projects.items()}
                with patch("benchmark_runtime_pair.run_jmh", side_effect=launch) as jmh:
                    collect(paths, folders, runs, suite, "standard", "audit", selection=selection)
                    self.assertEqual(12 * 2 * len(API), jmh.call_count)
                self.assertEqual((12, 4, 6, "1s", 0), runs["after"]["settings"])
            summarize_pair(self.root, "standard", runs, selection)
            text = (self.root / "summary.md").read_text()
            self.assertEqual(2 * len(API), text.count("15.50 | 17.50 | [2.00, 2.00]"))
            raw = self.projects["after"] / "dispatch/forks/11" / f"full-{method}.json"
            raw.unlink()
            with self.assertRaises(FileNotFoundError):
                summarize_pair(self.root, "standard", runs, selection)

    def test_hot_path_pairs_preserve_controls_and_verify_both_workloads(self):
        operations = ("findAndInvoke", "invokeDefault", "read")
        paths = {side: {engine: engine for engine in API} for side in self.projects}
        runs = {side: {"revision": side} for side in self.projects}

        def launch(cp, benchmark, target, settings, **case):
            result = [measurement(benchmark)]
            target.write_text(json.dumps(result))
            return result

        for suite in ("api", "dispatch"):
            plan = schedule(suite, "standard", selection="focus")
            self.assertEqual([], plan["cold"])
            for round_ in plan["warm"]:
                self.assertCountEqual([(e, n) for e, n, _ in round_], [(e, n) for e in API for n in operations])
            folders = {side: root / suite for side, root in self.projects.items()}
            with patch("benchmark_runtime_pair.run_jmh", side_effect=launch) as jmh:
                collect(paths, folders, runs, suite, "smoke", "audit", selection="focus")
            self.assertEqual(2 * len(operations) * len(API), jmh.call_count)
        summarize_pair(self.root, "smoke", runs, "focus")
        summary = (self.root / "summary.md").read_text()
        self.assertIn("## dispatch · findAndInvoke", summary)
        self.assertIn("## api · read", summary)
        self.assertEqual(6, summary.count("| reflektLite |"))
        raw = self.projects["after"] / "dispatch/forks/0/full-read.json"
        entry, = json.loads(raw.read_text())
        entry["benchmark"] = "perf.ApiCalls.read"
        raw.write_text(json.dumps([entry]))
        with self.assertRaisesRegex(ValueError, "JMH settings"):
            summarize_pair(self.root, "smoke", runs, "focus")

    def test_construction_pairs_cover_lookup_and_cached_calls(self):
        plan = schedule("api", "standard", selection="construction")
        self.assertEqual([], plan["cold"])
        methods = ("construct", "findAndConstruct", "invoke")
        for group in plan["warm"]:
            self.assertCountEqual([(e, n) for e, n, _ in group], [(e, n) for e in API for n in methods])
        with self.assertRaises((KeyError, ValueError)):
            schedule("dispatch", "standard", selection="construction")

        paths = {side: {engine: engine for engine in API} for side in self.projects}
        runs = {side: {"revision": side} for side in self.projects}
        folders = {side: root / "api" for side, root in self.projects.items()}

        def launch(cp, benchmark, target, settings):
            result = [measurement(benchmark)]
            target.write_text(json.dumps(result))
            return result

        with patch("benchmark_runtime_pair.run_jmh", side_effect=launch):
            collect(paths, folders, runs, "api", "smoke", "audit", selection="construction")
        summarize_pair(self.root, "smoke", runs, "construction")
        summary = (self.root / "summary.md").read_text()
        self.assertIn("## api · findAndConstruct", summary)
        self.assertEqual(len(methods), summary.count("| reflektLite |"))
        raw = folders["after"] / "forks/0/full-construct.json"
        raw.write_text(raw.read_text().replace("ApiCalls.construct", "ApiCalls.findAndConstruct"))
        with self.assertRaisesRegex(ValueError, "JMH settings"):
            summarize_pair(self.root, "smoke", runs, "construction")

    def test_handles_bracket_the_private_lookup_and_cached_invocation_costs(self):
        plan = schedule("handles", "standard")
        self.assertEqual([], plan["cold"])
        methods = {"findFunction", "findProperty", "invoke", "read"}
        self.assertGreaterEqual(len(plan["warm"]), 3)
        for group in plan["warm"]:
            self.assertCountEqual([(e, n) for e, n, _ in group], [(e, n) for e in API for n in methods])

    def test_each_handle_engine_runs_the_same_sources_and_refuses_stale_inputs(self):
        source = self.root / "fixture"
        for variant in ("main", "full", "lite"):
            (source / variant).mkdir(parents=True)
            (source / variant / "Fixture.kt").write_text(f"// {variant}")
        for folder in self.projects.values():
            pairs.install_handles(folder, source)
        work = [workload(folder, "handles") for folder in self.projects.values()]
        self.assertEqual(*work)
        target = self.projects["before"]
        for variant in ("main", "full", "lite"):
            original = target / "api-benchmarks/src" / variant / "Fixture.kt"
            original.write_text("changed")
            self.assertNotEqual(work[0], workload(target, "handles"))
            original.write_text(f"// {variant}")
        with self.assertRaisesRegex(ValueError, "overwrite"):
            pairs.install_handles(target, source)
        with self.assertRaises(ValueError):
            pairs.install_handles(self.root / "other", self.root / "absent")

    def test_generic_pairs_have_real_controls_and_no_unrelated_cold_path(self):
        plan = schedule("generic", "standard")
        self.assertEqual([], plan["cold"])
        self.assertEqual(4, len(plan["warm"]))
        for index, row in enumerate(plan["warm"]):
            first = ("before", "after")[index % 2]
            self.assertCountEqual(row, [[engine, "generic", first]
                                        for engine in ("full", "lite", "reflekt", "reflektLite")])

    def test_generic_identity_tracks_both_adapters_and_generated_arity(self):
        root = self.projects["before"]
        source = root / "api-benchmarks/src"
        for variant in ["calls", "callsLite", "callsFull"]:
            path = source / variant / "kotlin/perf/Target.kt"
            path.parent.mkdir(parents=True, exist_ok=True)
            original = workload(root, "generic")
            path.write_text("class Target")
            self.assertNotEqual(original, workload(root, "generic"))

    def test_generic_report_uses_original_forks_and_rejects_corrupted_results(self):
        for folder in self.projects.values():
            trial = folder / "generic/forks/0"
            trial.mkdir(parents=True)
            data = [measurement("perf.CallableFeatures.generic")]
            for name in ("full", "lite", "reflekt", "reflektLite"):
                (trial / f"{name}-generic.json").write_text(json.dumps(data))
        root = self.projects["before"].parent
        versions = {key: {"revision": key} for key in self.projects}
        summarize_pair(root, "smoke", versions, "generic")
        self.assertIn("| reflektLite | 10.00 | 10.00 | n/a |", (root / "summary.md").read_text())
        data[0]["threads"] = 4
        (trial / "reflekt-generic.json").write_text(json.dumps(data))
        with self.assertRaisesRegex(ValueError, "JMH settings"):
            summarize_pair(root, "smoke", versions, "generic")

    def test_timing_pairs_keep_correlated_drift_in_one_round(self):
        self.assertEqual((0, 0), margin([100, 200, 300], [105, 210, 315], 1.05, paired=True))
        with self.assertRaisesRegex(ValueError, "paired"):
            margin([10, 20], [10], 1, paired=True)

    def test_jmh_uses_the_expected_operation_iterations_and_batch_size(self):
        name = "perf.ApiCalls.invoke"
        for field in ("measurementIterations", "measurementBatchSize", "forks", "threads"):
            with self.subTest(field=field), self.assertRaisesRegex(ValueError, "JMH settings"):
                validate_entry({**measurement(name), field: 2}, name, PROFILES["smoke"])
        with self.assertRaisesRegex(ValueError, "JMH settings"):
            validate_entry(measurement(name), "perf.DispatchCalls.invoke", PROFILES["smoke"])
        with self.assertRaisesRegex(ValueError, "samples"):
            validate_entry(measurement(name, float("nan")), name, PROFILES["smoke"])

    def test_small_but_significant_control_shift_cannot_promote_a_regression(self):
        for observed, raw, expected in ((102, "met", "met"), (106, "missed", "incomparable")):
            row = {"verdict": raw}
            assess_controls(row, [100] * 3, [observed] * 3, [("full", [100] * 3, [102] * 3)], paired=True)
            self.assertTrue(row["controls"][0]["drift"])
            self.assertEqual(raw, row["rawVerdict"])
            self.assertEqual(expected, row["verdict"])

    def test_workload_changes_fail_before_preparing_or_timing(self):
        folders = {key: folder / "output" for key, folder in self.projects.items()}
        self.source(self.projects["after"]).write_text("fun invoke() = 2")
        with patch("benchmark_runtime_pair.prepare_api") as compile_api:
            with self.assertRaisesRegex(ValueError, "workload"):
                prepare(self.projects, folders, "api", {})
            compile_api.assert_not_called()
        work = workload(self.projects["before"], "api")
        with self.assertRaisesRegex(ValueError, "Kotlin"):
            dependencies(work, {"jars": {"kotlin-stdlib-2.4.21.jar": 100}}, {})

    def test_smoke_round_trip_uses_both_negative_controls_and_raw_forks(self):
        # Exercise the actual on-disk contract, substituting only the two JVM launches.
        cp = {key: {engine: key + engine for engine in API} for key in self.projects}
        for key, folder in self.projects.items():
            (folder / "scale").mkdir()
            metrics = {"clean": [{"kotlinMs": 1, "wallMs": 2}], "incremental": [{"kotlinMs": 1, "wallMs": 2}],
                       "size": {"providers": 3, "indexCompressedBytes": 1, "directories": 1, "jarBytes": 2,
                                "dependencies": {"reflekt-runtime-1.jar": 1, "kotlin-stdlib-2.5.0.jar": 1}}}
            control = dict(metrics, size=dict(metrics["size"], providers=0, directories=0, indexCompressedBytes=0))
            scale = dict(revision="same", platform="host", java="jdk", published={"core": "same"},
                         warmups=1, daemon=1 if key == "before" else 2, workload=workload(folder, "api"),
                         results={"3": {"full": control, "reflekt": metrics}})
            (folder / "scale/measurements.json").write_text(json.dumps(scale))

        def launch(path, benchmark, target, settings):
            result = [measurement(benchmark)]
            target.write_text(json.dumps(result))
            return result

        for suite in ("api", "dispatch"):
            folders = {key: folder / suite for key, folder in self.projects.items()}
            for folder in folders.values():
                folder.mkdir()
            runs = {key: dict(revision="same", platform="host", java="jdk", published={"core": "same"},
                              artifacts={engine: {"jars": {"kotlin-stdlib-2.5.0.jar": 1}} for engine in API},
                              workload=workload(self.projects[key], suite), suite=suite, profile="smoke",
                              settings=PROFILES["smoke"]) for key in self.projects}
            with patch("benchmark_runtime_pair.run_jmh", side_effect=launch) as jmh, \
                    patch("benchmark_runtime_pair.first_use", return_value={"firstUseMs": 5, "wallMs": 12}) as start:
                collect(cp, folders, runs, suite, "smoke", "audit")
            self.assertEqual(2 * len(API), start.call_count)
            self.assertEqual(2 * len(API) * len(OPERATIONS[suite]), jmh.call_count)
            for i in range(0, jmh.call_count, 2):
                first, second = [call.args for call in jmh.call_args_list[i:i + 2]]
                self.assertEqual(first[1], second[1])
                self.assertNotEqual(first[0], second[0])

        runs = [read_run(folder, "same", "smoke") for folder in self.projects.values()]
        rows = report(*runs, "smoke")
        self.assertTrue(all(row["verdict"] == "preview" for row in rows))
        row = next(r for r in rows if r["metric"] == "dispatch · reflektLite invoke" and r["unit"] == "ns/op")
        self.assertEqual(["dispatch · lite invoke", "dispatch · reflektLite direct"],
                         [control["metric"] for control in row["controls"]])
        after = self.projects["after"] / "api/measurements.json"
        data = json.loads(after.read_text())
        for key, invalid in (("firstUseMs", True), ("wallMs", -1), ("wallMs", 4), ("wallMs", float("inf")),
                             ("firstUseMs", float("nan")), ("firstUseMs", "5"), ("wallMs", None)):
            changed = json.loads(json.dumps(data))
            changed["cold"]["reflekt"][0][key] = invalid
            after.write_text(json.dumps(changed))
            with self.subTest(field=key, bad=invalid), self.assertRaisesRegex(ValueError, "fresh JVM"):
                read_run(self.projects["after"], "same", "smoke")
        after.write_text(json.dumps(data))
        dispatch = self.projects["after"] / "dispatch/measurements.json"
        old = dispatch.read_text()
        dispatch.write_text(json.dumps(dict(json.loads(old), classpathProtocol=1)))
        with self.assertRaisesRegex(ValueError, "Mixed runtime classpath"):
            read_run(self.projects["after"], "same", "smoke")
        dispatch.write_text(old)
        with self.assertRaisesRegex(ValueError, "protocol"):
            report(runs[0], dict(runs[1], startupProtocol=1), "smoke")
        after.write_text(json.dumps(dict(data, startupProtocol=99)))
        with self.assertRaisesRegex(ValueError, "protocol"):
            read_run(self.projects["after"], "same", "smoke")
        changed = list(data["settings"])
        changed[-1] += 1
        after.write_text(json.dumps(dict(data, settings=changed)))
        with self.assertRaisesRegex(ValueError, "profiles"):
            read_run(self.projects["after"], "same", "smoke")
        samples = data["cold"]["full"]
        data["cold"]["full"] = []
        after.write_text(json.dumps(data))
        with self.assertRaisesRegex(ValueError, "Incomplete"):
            read_run(self.projects["after"], "same", "smoke")
        data["cold"]["full"] = samples
        data["schedule"]["warm"][0].pop()
        after.write_text(json.dumps(data))
        with self.assertRaisesRegex(ValueError, "schedule"):
            read_run(self.projects["after"], "same", "smoke")
        raw = self.projects["before"] / "api/forks/0/full-read.json"
        changed = json.loads(raw.read_text())
        changed[0]["primaryMetric"]["rawData"][0][0] = 99
        raw.write_text(json.dumps(changed))
        with self.assertRaisesRegex(ValueError, "raw forks"):
            read_run(self.projects["before"], "same", "smoke")
