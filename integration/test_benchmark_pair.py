import os
from pathlib import Path
import re
import tempfile
import unittest
from unittest.mock import patch
from zipfile import ZipFile

from benchmark import SERVICE
from benchmark_inputs import MODULES, fingerprint, inputs
import benchmark_pair
from benchmark_pair import measure, trial_order
from benchmark_scale import footprint
from compare_budgets import report


def measured(pid, engine, clean):
    tasks = {":scale:compileKotlin": [3, 4, "executed"], ":scale:jar": [5, 6, "executed"],
             ":scale:scaleClasspath": [7, 8, "executed"]}
    if clean:
        tasks[":scale:clean"] = [1, 2, "executed"]
    if engine == "reflekt":
        tasks[":scale:indexReflekt"] = [4, 5, "executed"]
    return dict(kotlinMs=1, wallMs=10, gradle=dict(daemon=pid, engine=engine, tasks=tasks))


class PairTest(unittest.TestCase):
    def setUp(self):
        work = tempfile.TemporaryDirectory()
        self.addCleanup(work.cleanup)
        self.root = Path(work.name)

    def classpath(self, engine, *runtime, count=3):
        jar = self.root / engine / "scale.jar"
        jar.parent.mkdir(exist_ok=True)
        with ZipFile(jar, "w") as archive:
            if engine == "reflekt":
                archive.writestr(SERVICE, "perf.Directory\n")
                archive.writestr("perf/Directory.class", b"")
                for i in range(count):
                    archive.writestr(f"perf/ReflektIndex_{i:024x}.class", b"")
        dependencies = ("kotlin-reflect",) if engine == "full" else runtime
        files = [self.root / (name + "-2.5.0.jar") for name in (*dependencies, "kotlin-stdlib")]
        for file in files:
            file.touch()
        return os.pathsep.join(map(str, (jar, *files)))

    def test_build_pair_allows_split_artifacts_for_both_revisions(self):
        projects = {name: self.root / name for name in ("before", "after")}
        paths = {engine: self.classpath(engine, "reflekt-core", "reflekt-runtime") for engine in ("full", "reflekt")}
        for i, folder in enumerate(projects.values()):
            (folder / "scale/src/main/kotlin").mkdir(parents=True)
            (folder / "settings.gradle.kts").write_text(
                'kotlin("jvm") version providers.gradleProperty("compiler").getOrElse("2.5.0")\n')

        def compiled(project, engine, clean, heap):
            pid = list(projects.values()).index(project) + 1
            (project / "gradle.pid").write_text(str(pid))
            return (paths[engine],), measured(pid, engine, clean)

        manifest = {module: fingerprint(self.root / f"{module}-2.5.0.jar")
                    for module in ("reflekt-core", "reflekt-runtime")}
        info = {key: {"classpathProtocol": 1, "published": manifest} for key in projects}
        with patch("benchmark_scale.compile_model", side_effect=compiled), patch("builtins.print"):
            results, _, _ = measure(projects, projects, "smoke", info)
        for i, key in enumerate(projects):
            for row in results[key].values():
                for phase in ("clean", "incremental"):
                    self.assertEqual(i + 1, row[phase][0].pop("daemon"))
                    self.assertEqual(i + 1, row[phase][0]["gradle"].pop("daemon"))
        self.assertEqual(results["before"], results["after"])

    def test_collector_rotates_fresh_fixtures_and_verifies_actual_daemon_selection(self):
        roots = {side: self.root / side for side in ("before", "after")}
        folders = {side: root / "logs" for side, root in roots.items()}
        for root in roots.values():
            fixture = root / "integration"
            (fixture / "scale/src/main/kotlin").mkdir(parents=True)
            (fixture / "settings.gradle.kts").write_text(
                'kotlin("jvm") version providers.gradleProperty("compiler").getOrElse("2.5.0")\n')
        paths = {e: self.classpath(e, "reflekt-core", "reflekt-runtime", count=500) for e in ("full", "reflekt")}
        manifest = {module: fingerprint(self.root / f"{module}-2.5.0.jar")
                    for module in ("reflekt-core", "reflekt-runtime")}
        info = {key: {"classpathProtocol": 1, "published": manifest} for key in roots}
        calls, pids, destinations = [], {}, set()

        def compiled(project, engine, clean, heap):
            pid = pids.setdefault(project, len(pids) + 100)
            (project / "gradle.pid").write_text(str(pid))
            args = (project / "gradle.properties").read_text()
            log = re.search(r'codecache=warning:file=([^"]+)', args).group(1).replace("%p", str(pid))
            Path(log).touch()
            destinations.add(Path(log).parent)
            calls.append((project.parent.parent.name, engine, clean))
            return (paths[engine],), measured(pid, engine, clean)

        with patch("benchmark_scale.compile_model", side_effect=compiled), patch("builtins.print"):
            reports = benchmark_pair.collect(roots, folders, "standard", info)
        self.assertEqual(24, len(pids))
        self.assertEqual(24, len(destinations))
        self.assertTrue(all(not project.exists() for project in pids))
        self.assertEqual(reports["before"]["buildPair"], reports["after"]["buildPair"])
        expected = [(side, engine, clean) for i in range(12) for trial in range(-5, 11)
                    for side, engine in trial_order(trial + i) for clean in (True, False)]
        self.assertEqual(expected, calls)
        for run in reports.values():
            self.assertEqual(3, run["buildProtocol"])
            self.assertEqual(list(range(12)), [series["id"] for series in run["series"]])
            for entry in run["series"]:
                self.assertEqual(5, entry["warmups"])
                for row in entry["results"][500].values():
                    for phase in ("clean", "incremental"):
                        self.assertEqual([entry["daemon"]] * 11, [s["daemon"] for s in row[phase]])

    def test_collector_rejects_reuse_or_ignored_daemon_selection(self):
        roots = {side: self.root / side for side in ("before", "after")}
        for root in roots.values():
            (root / "integration").mkdir(parents=True)

        def measured(projects, folders, profile, info, **kwargs):
            for i, folder in enumerate(folders.values()):
                folder.mkdir(parents=True)
                if log:
                    (folder / f"codecache-{i + 1}.txt").write_text(
                        "[warning][codecache] CodeCache is full." if log == "full" else "")
            return {key: {} for key in roots}, {"before": 1, "after": 2}, {"sha256": "same"}

        for log, reason in ((True, "reused"), (False, "selection"), ("full", "CodeCache")):
            with self.subTest(log=log), patch("benchmark_pair.measure", side_effect=measured):
                with self.assertRaisesRegex(ValueError, reason):
                    benchmark_pair.collect(roots, roots, "standard", {})

    def test_incompatible_inputs_cannot_receive_a_budget_verdict(self):
        trial = [{"kotlinMs": 11}]
        indexed = {"clean": trial, "incremental": trial,
                   "size": {"dependencies": {"reflekt-runtime-1.jar": 100}, "indexCompressedBytes": 100}}
        base = dict(java="17", platform="host", scale={"full": indexed, "reflekt": indexed},
                    workloads={"scale": {"kotlin": "2.5.0", "sha256": "aa", "jars": {"kotlin-stdlib-2.5.0.jar": 12}}})
        report(base, base, "smoke", builds_only=True)
        for field, value in (("kotlin", "2.4.21"), ("sha256", "bb"), ("jars", {"kotlin-stdlib-2.4.21.jar": 12}),
                             ("jars", {"kotlin-stdlib-2.5.0.jar": 1})):
            other = {**base, "workloads": {"scale": {**base["workloads"]["scale"], field: value}}}
            with self.subTest(field=field), self.assertRaisesRegex(ValueError, "workload"):
                report(base, other, "smoke", builds_only=True)

    def test_mixed_or_incomplete_layout_never_passes(self):
        baseline = self.classpath("reflekt", "runtime")
        footprint(baseline, "reflekt", 3, allow_legacy=True)
        with self.assertRaises(RuntimeError):
            footprint(baseline, "reflekt", 3)
        for layout in (("runtime", "reflekt-core", "reflekt-runtime"), ("reflekt-core",), ("reflekt-runtime",)):
            with self.subTest(layout=layout), self.assertRaises(RuntimeError):
                footprint(self.classpath("reflekt", *layout), "reflekt", 3, allow_legacy=True)

    def test_baseline_tracks_published_binaries_for_both_layouts(self):
        (self.root / "gradle.properties").write_text("version=1\n")
        for modules in (("runtime", "compiler", "compiler-k250", "gradle-plugin"),
                        tuple("reflekt-" + module for module in MODULES)):
            for name in modules:
                folder = self.root / "build/repo/io/heapy/reflekt" / name / "1"
                folder.mkdir(parents=True)
                (folder / (name + "-1.jar")).write_bytes(b"fixture")
            with patch("subprocess.check_output", side_effect=["revision", ""]):
                identity = inputs(self.root)
            self.assertEqual(set(modules), set(identity["published"]))

    def test_adapter_schedule_covers_the_ten_conditions_with_alternating_order(self):
        for i in range(10):
            engines = ("full", "reflekt", "reflektFull", "lite", "reflektLite")
            row = trial_order(i, engines)
            self.assertCountEqual(row, [(r, e) for r in ("before", "after") for e in engines])
            self.assertEqual(row[0][0], "before" if i % 2 == 0 else "after")
            self.assertEqual(row[0][1], engines[i // 2])

    def test_adapter_input_digest_includes_lite_source(self):
        from benchmark_workload import workload
        for name in ("full", "lite", "main"):
            d = self.root / "scale/src" / name
            d.mkdir(parents=True)
            (d / "Api.kt").write_text("class Api")
        (self.root / "settings.gradle.kts").write_text(
            'kotlin("jvm") version providers.gradleProperty("compiler").getOrElse("2.5.0")\n')
        baseline = workload(self.root, "scale")
        with_lite = workload(self.root, "adapters")
        (self.root / "scale/src/lite/Api.kt").write_text("class Changed")
        self.assertEqual(baseline, workload(self.root, "scale"))
        self.assertNotEqual(with_lite, workload(self.root, "adapters"))
