import contextlib
import json
from pathlib import Path
import shutil
import tempfile
import unittest
from unittest.mock import patch
from zipfile import ZipFile

import benchmark_matrix as matrix
from benchmark_inputs import CLASSPATH_PROTOCOL, MODULES, fingerprint
from matrix_evidence import replay

AFTER = "a" * 40


def observation(operation, count, threads):
    def metric(unit, score):
        return dict(score=score, scoreUnit=unit, rawData=[[score + i] * 6 for i in (-1, 0, 1)])

    return dict(benchmark="perf." + operation, jmhVersion="1.37", mode="avgt", threads=threads, forks=3,
                jvm="/jdk/bin/java", jdkVersion="17.0.1", vmName="OpenJDK 64-Bit Server VM", vmVersion="17.0.1+2",
                warmupTime="1 s", measurementTime="1 s", warmupIterations=4, jvmArgs=matrix.JAVA[1:],
                measurementIterations=6, warmupBatchSize=1, measurementBatchSize=1,
                primaryMetric=metric("ns/op", 50.0), secondaryMetrics={"gc.alloc.rate.norm": metric("B/op", 16.0)},
                **({"params": {"count": str(count)}} if count is not None else {}))


def bytecode(suite, engine):
    source = {"calls": "Arity", "receivers": "PairRoute", "discovery": "DiscoveryKt"}[suite]
    code = {
        "reflekt": "indexedCallable: indexedSingleMember: indexedMemberTarget: indexedClassFlag: "
                   "indexedSingleConstructor: indexedConstructorTarget: indexedCallSuspend: indexedAnnotations:",
        "reflektLite": "LiteKt.liteClass: liteSingleMember: liteCallSuspend:",
        "full": "KCallables.callSuspend:",
        "lite": "getLiteKClass: KCallables.callSuspend:",
    }
    return f"public final class perf.{source} {{\n{code[engine]} KCallable.getReturnType:\n}}\n"


class MatrixEvidenceTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name) / "matrix"
        self.root.mkdir()
        (self.root / "cpu.txt").write_text("Model name:  Test CPU\n")
        self.lib = Path(temp.name) / "inputs"
        self.lib.mkdir()
        published = {}
        for module in MODULES:
            jar = self.lib / f"reflekt-{module}-2.0.jar"
            jar.write_text(module)
            published["reflekt-" + module] = fingerprint(jar)
        info = dict(revision=AFTER, dirty=False, published=published, classpathProtocol=CLASSPATH_PROTOCOL)
        with contextlib.ExitStack() as stack:
            for name, value in {
                "OUTPUT": self.root, "inputs": lambda: info, "verify_inputs": lambda _: None,
                "consumer": lambda _: contextlib.nullcontext(self.lib), "arities": lambda _: None,
                "endpoints": lambda *a, **k: None, "prepare_api": self.prepare,
            }.items():
                stack.enter_context(patch.object(matrix, name, value))
            stack.enter_context(patch.object(matrix.receiver_order, "probe", self.probe))
            stack.enter_context(patch("sys.argv", ["benchmark_matrix.py", "--suite", "all", "--profile", "standard"]))
            run = stack.enter_context(patch.object(matrix.subprocess, "run", side_effect=self.measure))
            matrix.main()
        self.report = json.loads((self.root / "measurements.json").read_text())
        self.assertEqual([entry["argv"] for entry in self.report["launches"]], [c.args[0] for c in run.call_args_list])

    def save(self):
        (self.root / "measurements.json").write_text(json.dumps(self.report))
        (self.root / "summary.md").write_text(matrix.render_summary(self.report))

    def prepare(self, project, engine, dispatch, suite, directory, *, published):
        code = directory / f"{engine}.bytecode.txt"
        code.write_text(bytecode(suite, engine))
        cases = sorted(matrix.expected(suite, engine))
        app = self.lib / "api-benchmarks.jar"
        with ZipFile(app, "w") as jar:
            for name in {op.replace(".", "_") for op, _ in cases}:
                jar.writestr(f"perf/jmh_generated/{name}_jmhTest.class", engine)
            if engine.startswith("reflekt"):
                jar.writestr("perf/ReflektIndex_generated.class", b"idx")
        names = ["kotlin-stdlib-2.5.0", "jmh-core-1.37"]
        if engine.startswith("reflekt"):
            names += ["reflekt-runtime-2.0", "reflekt-core-2.0"]
        if engine in ("lite", "reflektLite"):
            names.append("kotlinx.reflect.lite-1.2.0-RC")
        if engine == "reflektLite":
            names.append("reflekt-lite-2.0")
        if engine == "full":
            names.append("kotlin-reflect-2.5.0")
        if suite == "discovery":
            names.append("reflekt-dsl-2.0")
        files = [app, *(self.lib / (name + ".jar") for name in names)]
        for file in files:
            if not file.exists():
                file.write_text(file.name)
        entries = [dict(name=f.name, **fingerprint(f)) for f in files]
        return ":".join(map(str, files)), dict(jars={f.name: f.stat().st_size for f in files}, classpath=entries,
                                                indexCompressedBytes=3 if engine.startswith("reflekt") else 0)

    @staticmethod
    def probe(folder, engine, cp, jars, counts):
        lines = [" ".join(e["sha256"] for e in jars)]
        for count in counts:
            results = [f"{i-17} {i} {i} {i}" for i in range(2234, 2234 + count)] * 2
            lines.append(" ".join([str(count), *results]))
        (folder / f"{engine}.order").write_text("\n".join(lines))

    @staticmethod
    def measure(argv, check):
        target = Path(argv[-1])
        engine, threads = target.stem.split("-")
        cases = sorted(matrix.expected(target.parent.name, engine))
        target.write_text(json.dumps([observation(*case, int(threads)) for case in cases]))

    def test_exact_complete_relocated_matrix_is_replayed_without_processes(self):
        relocated = self.root.rename(self.root.with_name("download"))
        with patch("subprocess.Popen", side_effect=AssertionError("replay started a process")):
            data = replay(relocated, AFTER)
        self.assertEqual(248, len(data["results"]))
        self.assertEqual(17, len(data["launches"]))
        self.assertEqual(self.report, data)
        with self.assertRaises(ValueError):
            replay(relocated, "b" * 40)
        with self.assertRaises(ValueError):
            replay(relocated, AFTER, legacy=True)

    def test_legacy_is_explicit_and_still_recomputes_every_row(self):
        shutil.rmtree(self.root / "jars")
        del self.report["matrixProtocol"], self.report["launches"]
        for artifact in self.report["artifacts"].values():
            del artifact["bytecode"]
        self.save()
        with self.assertRaises(ValueError):
            replay(self.root, AFTER)
        self.assertEqual(self.report, replay(self.root, AFTER, legacy=True))
        self.report["results"][0]["bytes"] += 1
        self.save()
        with self.assertRaises(ValueError):
            replay(self.root, AFTER, legacy=True)

    def test_every_metric_and_input_is_checked_even_if_the_summary_was_regenerated(self):
        row = self.report["results"][1]
        argv = self.report["launches"][0]["argv"]
        artifact = self.report["artifacts"]["calls-reflekt"]
        for item, key, value in (
            (row, "ns", 9.0), (row, "bytes", 87.0), (row, "forkCI95", 0), (row, "bytesCI95", 0),
            (row, "threads", True), (row, "count", False), (self.report, "dirty", True),
            (self.report, "matrixProtocol", True), (self.report, "profile", "quick"),
            (self.report, "settings", [3, 4, 5, "1s", 21]), (self.report, "classpathProtocol", True),
            (self.report, "receiverEngines", ["reflekt"]), (self.report, "launches", self.report["launches"][:-1]),
            (argv, argv.index("-f") + 1, "1"), (argv, argv.index("-cp") + 1, "/wrong.jar"),
            (argv, -1, "/tmp/other.json"), (artifact, "indexCompressedBytes", 2),
            (artifact["classpath"][1], "sha256", "0" * 64), (artifact, "classpath", artifact["classpath"][::-1]),
            (artifact["classpath"][-1], "sha256", "0" * 64), (artifact, "jars", dict(reversed(artifact["jars"].items()))),
        ):
            with self.subTest(key=key):
                old = item[key]
                item[key] = value
                self.save()
                with self.assertRaises(ValueError):
                    replay(self.root, AFTER)
                item[key] = old

    def test_output_must_be_self_contained_and_use_the_correct_adapter(self):
        path = self.root / "calls/lite.bytecode.txt"
        path.write_text(bytecode("calls", "full"))
        self.report["artifacts"]["calls-lite"]["bytecode"] = fingerprint(path)
        self.save()
        with self.assertRaises(ValueError):
            replay(self.root, AFTER)
        path.write_text(bytecode("calls", "lite"))
        self.report["artifacts"]["calls-lite"]["bytecode"] = fingerprint(path)
        self.save()
        original = path.rename(self.lib / "moved")
        path.symlink_to(original)
        with self.assertRaises(ValueError):
            replay(self.root, AFTER)

    def test_unexpected_details_cannot_switch_the_artifact_to_a_scale_classpath(self):
        artifact = self.report["artifacts"]["calls-full"]
        artifact.update(size={"dependencies": artifact["jars"]}, runtimeJars=artifact["classpath"])
        self.save()
        with self.assertRaises(ValueError):
            replay(self.root, AFTER)

    def test_recomputed_fingerprints_cannot_hide_changes_to_jmh(self):
        target = self.root / "calls/reflekt-1.json"
        original = target.read_text()
        for field in ("ns", "bytes", "threads", "forks", "vmVersion", "duplicate", "missing"):
            with self.subTest(field=field):
                raw = json.loads(original)
                if field in ("ns", "bytes"):
                    metric = raw[0]["primaryMetric"] if field == "ns" else raw[0]["secondaryMetrics"]["gc.alloc.rate.norm"]
                    metric["rawData"][1][0] += 1
                elif field == "duplicate":
                    raw.append(raw[0])
                elif field == "missing":
                    raw.pop()
                else:
                    raw[0][field] = "changed" if field == "vmVersion" else 4
                target.write_text(json.dumps(raw))
                self.report["launches"][0]["raw"] = fingerprint(target)
                self.save()
                with self.assertRaises(ValueError):
                    replay(self.root, AFTER)

    def test_changed_receipts_files_and_missing_or_extra_trials_fail_closed(self):
        for path in (self.root / "summary.md", self.root / "receivers/full.order",
                     self.root / "calls/full.bytecode.txt", self.root / "receivers/lite-16.json",
                     next((self.root / "jars").rglob("api-benchmarks.jar")), self.root / "measurements.json"):
            with self.subTest(name=path.name):
                saved = path.read_bytes()
                if path.name == "measurements.json":
                    path.write_bytes(b'{"dirty":false,' + saved[1:])
                else:
                    path.write_bytes(saved + b"\n")
                with self.assertRaises(ValueError):
                    replay(self.root, AFTER)
                path.write_bytes(saved)
        extra = self.root / "calls/lite-2.json"
        extra.write_text("[]")
        with self.assertRaises(ValueError):
            replay(self.root, AFTER)
        extra.unlink()
        (self.root / "discovery/reflekt-1.json").unlink()
        with self.assertRaises(ValueError):
            replay(self.root, AFTER)
