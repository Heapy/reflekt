import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
from zipfile import ZipFile

from benchmark import SERVICE
from benchmark_inputs import MODULES, fingerprint, inputs
from benchmark_pair import measure
from benchmark_scale import footprint
from compare_budgets import report


class PairTest(unittest.TestCase):
    def setUp(self):
        work = tempfile.TemporaryDirectory()
        self.addCleanup(work.cleanup)
        self.root = Path(work.name)

    def classpath(self, engine, *runtime):
        jar = self.root / engine / "scale.jar"
        jar.parent.mkdir(exist_ok=True)
        with ZipFile(jar, "w") as archive:
            if engine == "reflekt":
                archive.writestr(SERVICE, "perf.Directory\n")
                archive.writestr("perf/Directory.class", b"")
                for i in range(3):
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
            (folder / "gradle.pid").write_text(str(i + 1))

        def compiled(project, engine, clean, heap):
            return (paths[engine],), {"kotlinMs": 1}

        manifest = {module: fingerprint(self.root / f"{module}-2.5.0.jar")
                    for module in ("reflekt-core", "reflekt-runtime")}
        info = {key: {"classpathProtocol": 1, "published": manifest} for key in projects}
        with patch("benchmark_scale.compile_model", side_effect=compiled), patch("builtins.print"):
            results, _, _ = measure(projects, projects, "smoke", info)
        self.assertEqual(results["before"], results["after"])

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
