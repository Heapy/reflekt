import hashlib
import json
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

from benchmark import check_dependencies
from benchmark_allocations import prepare
from benchmark_inputs import resolved_jars, verified_sizes
from benchmark_scale import build
from benchmark_workload import dependencies, require_same
from compare_budgets import read_run, report


def record(name, data):
    return dict(name=name, bytes=len(data), sha256=hashlib.sha256(data).hexdigest())


class ClasspathTest(unittest.TestCase):
    def setUp(self):
        work = tempfile.TemporaryDirectory()
        self.addCleanup(work.cleanup)
        self.project = Path(work.name)

    def test_isolated_engines_reject_duplicate_reflection_versions(self):
        jars = {"kotlin-reflect-2.5.0.jar": 3, "kotlin-reflect-2.4.21.jar": 3}
        with self.assertRaises(RuntimeError):
            check_dependencies("full", jars)

    def test_scale_edit_may_change_the_application_but_not_its_dependencies(self):
        app, stdlib = self.project / "scale.jar", self.project / "kotlin-stdlib-2.5.0.jar"
        app.write_bytes(b"first")
        stdlib.write_bytes(b"jar")
        cp = os.pathsep.join(map(str, (app, stdlib)))
        row = {}
        with patch("benchmark_scale.compile_model", return_value=((cp,), {})):
            _, clean = build(self.project, "full", True, None, row, {})
            app.write_bytes(b"other")
            _, edit = build(self.project, "full", False, None, row, {})
            self.assertNotEqual(clean["application"], edit["application"])
            stdlib.write_bytes(b"bar")
            with self.assertRaisesRegex(ValueError, "classpath changed"):
                build(self.project, "full", False, None, row, {})

    def test_handle_classpath_excludes_build_directories_and_rejects_foreign_binaries(self):
        jar = self.project / "reflekt-runtime-1.jar"
        jar.write_bytes(b"v1")
        cp = os.pathsep.join(map(str, (self.project, jar)))
        entries = resolved_jars(cp, application=None)
        self.assertEqual([record(jar.name, b"v1")], entries)
        with self.assertRaisesRegex(ValueError, "published"):
            verified_sizes(entries, {"reflekt-runtime": {"bytes": 2, "sha256": hashlib.sha256(b"v2").hexdigest()}})
        with self.assertRaisesRegex(ValueError, "published"):
            verified_sizes([record("reflekt-compiler-1.jar", b"v1")], {
                "reflekt-compiler": {"bytes": 2, "sha256": hashlib.sha256(b"v1").hexdigest()}})

    def test_same_external_libraries_in_order_across_runtime_layouts(self):
        stdlib = record("kotlin-stdlib-2.5.0.jar", b"stdlib")
        for module in ("kotlin-reflect", "kotlinx.reflect.lite"):
            library = record(module + "-1.jar", b"dependency")

            def identify(runtime, external):
                entries = [record("api-benchmarks.jar", b"program")]
                entries += [record(name + "-1.jar", name.encode()) for name in runtime] + external
                artifact = dict(classpath=entries, jars={item["name"]: item["bytes"] for item in entries})
                published = {name: dict(bytes=len(name), sha256=hashlib.sha256(name.encode()).hexdigest())
                             for name in runtime}
                return dependencies({"kotlin": "2.5.0"}, artifact, dict(classpathProtocol=1, published=published))

            legacy = identify(["runtime"], [library, stdlib])
            split = ["reflekt-runtime", "reflekt-core",
                     "reflekt-lite" if module.startswith("kotlinx") else "reflekt-fallback"]
            require_same({"before": legacy, "after": identify(split, [library, stdlib])})
            changed = record(library["name"], b"dependencx")
            for other in ([changed, stdlib], [stdlib, library]):
                with self.subTest(module=module, other=other), self.assertRaisesRegex(ValueError, "workload"):
                    require_same({"before": legacy, "after": identify(split, other)})

    def test_saved_scale_reports_cannot_drop_hashes_or_invent_a_published_runtime(self):
        path = self.project / "scale/measurements.json"
        path.parent.mkdir()
        stdlib = record("kotlin-stdlib-2.5.0.jar", b"stdlib")
        runtime = record("runtime-1.jar", b"v1")

        def engine(*jars):
            size = dict(providers=3, indexCompressedBytes=1, dependencies={jar["name"]: jar["bytes"] for jar in jars})
            return dict(size=size, clean=[{"kotlinMs": 1}], incremental=[{"kotlinMs": 1}], runtimeJars=jars)

        scale = {"full": engine(record("kotlin-reflect-2.5.0.jar", b"full"), stdlib),
                 "reflekt": engine(runtime, stdlib)}
        data = dict(revision="sample", java="jdk", platform="host", workload={"sha256": "abc", "kotlin": "2.5.0"},
                    published={"runtime": {"bytes": 2, "sha256": runtime["sha256"]}}, results={"3": scale},
                    classpathProtocol=1)

        def replay():
            path.write_text(json.dumps(data))
            return read_run(self.project, "sample", "smoke", builds_only=True)

        checked = replay()
        runtime["sha256"] = hashlib.sha256(b"v2").hexdigest()
        with self.assertRaisesRegex(ValueError, "published"):
            replay()
        for row in scale.values():
            del row["runtimeJars"]
        with self.assertRaisesRegex(ValueError, "protocol"):
            replay()
        del data["classpathProtocol"]
        archived = replay()
        report(archived, archived, "smoke", builds_only=True)
        with self.assertRaisesRegex(ValueError, "workload"):
            report(archived, checked, "smoke", builds_only=True)

    def test_allocation_probe_rejects_replaced_repeated_and_reordered_jars(self):
        # Never launch a benchmark. Only dependency verification runs for real.
        folder = self.project / "api-benchmarks/build/full"
        folder.mkdir(parents=True)
        (folder / "full.bytecode.txt").write_text("same code")
        app, full, stdlib = [folder / name for name in
                             ("api-benchmarks.jar", "kotlin-reflect-2.5.0.jar", "kotlin-stdlib-2.5.0.jar")]
        for path in (app, full, stdlib):
            path.write_bytes(b"abc")
        expected = [record(f.name, f.read_bytes()) for f in (app, full, stdlib)]
        report = {"classpathProtocol": 1, "published": {}, "workload": {"kotlin": "2.5.0"}, "artifacts": {
            "full": {"jars": {f["name"]: f["bytes"] for f in expected}, "classpath": expected}}}

        def verify(*deps):
            cp = os.pathsep.join(map(str, (app, *deps)))
            (folder / "classpath.txt").write_text(cp)
            with patch("benchmark_allocations.gradle"), patch("subprocess.check_output", return_value="same code"), \
                    patch("subprocess.run"):
                prepare(self.project, "api", "full", folder, report)

        app.write_bytes(b"probe added")
        verify(full, stdlib)
        with self.subTest("duplicate"), self.assertRaises(ValueError):
            verify(full, stdlib, full)
        with self.subTest("order"), self.assertRaises(ValueError):
            verify(stdlib, full)
        full.write_bytes(b"abd")
        with self.subTest("byte"), self.assertRaises(ValueError):
            verify(full, stdlib)
