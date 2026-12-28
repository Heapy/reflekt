from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

from classfiles import Report
from test_benchmark_runtime_pair import measurement


class HotPathsTest(unittest.TestCase):
    site = "golden/StaticKt.literalFlag()Z"
    benchmark = "perf.HotStatic.literalFlag"
    identity = "ab" * 32

    def test_driver_must_delegate_to_the_reviewed_site_once_without_allocating(self):
        from hot_allocations import bridges
        entry = "perf/HotStatic.literalFlag()Z"
        method = ("METHOD", "perf/HotStatic", "literalFlag", "()Z", "1", "4")
        direct = ("CALL", entry, "INVOKESTATIC", "golden/StaticKt", "literalFlag", "()Z")
        end = ("CONTROL", entry, "IRETURN")
        self.assertEqual({self.benchmark: self.site}, bridges(Report((method, direct, end)), [self.site]))
        for changes in ((), (direct, direct), ((*direct[:-2], "liteFlag", "()Z"),),
                        ((*direct[:-1], "(I)Z"),), (direct, ("ALLOC", entry, "NEW", "java/lang/Object")),
                        (direct, ("INDY", entry, "get", "()Ljava/lang/Object;")),
                        (direct, ("CONTROL", entry, "IFEQ"))):
            with self.subTest(changes=changes), self.assertRaises(ValueError):
                bridges(Report((method, *changes, end)), [self.site])
        with self.assertRaises(ValueError):
            bridges(Report((method, direct)), [self.site])

    def test_annotated_setup_and_actual_average_time_loop_must_reach_the_driver(self):
        from hot_allocations import verify_routes
        caller = "perf/jmh_generated/HotStatic_literalFlag_jmhTest."
        state = "perf/jmh_generated/HotStatic_jmhType"
        setup = ("CALL", "perf/HotStatic.setup()V", "INVOKESTATIC", "perf/Fixture", "verify",
                 "(Ljava/lang/String;Ljava/lang/Class;)V")
        init = ("CALL", caller + "_jmh_tryInit_f_hotstatic0_0()V", "INVOKEVIRTUAL", state, "setup", "()V")
        sample = ("CALL", caller + "literalFlag_avgt_jmhStub()V", "INVOKEVIRTUAL", state, "literalFlag", "()Z")
        cases = {self.benchmark: self.site}
        verify_routes(Report((setup, init, sample)), cases)
        for rows in ((init, sample), (setup, sample), (setup, init), (setup, init, sample, sample),
                     (setup, init, (*sample[:-2], "liteFlag", "()Z")),
                     (setup, init, (*sample[:-1], "(I)Z"))):
            with self.assertRaises(ValueError):
                verify_routes(Report(rows), cases)

    def test_measurement_requires_the_same_jar_and_jmh_configuration_as_the_asm_scan(self):
        from hot_allocations import evidence

        def validate(*entries):
            return evidence(list(entries), {self.benchmark: self.site}, self.identity, "smoke")

        row = dict(measurement(self.benchmark), params={"artifact": self.identity})
        result = validate(row)[self.site]
        self.assertEqual(self.benchmark, result["benchmark"])
        self.assertEqual(1, result["bytesPerOp"])
        self.assertIsNone(result["bytesCI95"])
        for records in ([], [row, row], [dict(row, params={"artifact": "cd" * 32})],
                        [dict(row, benchmark="perf.ApiCalls.metadata")], [dict(row, params={})],
                        [dict(row, jmhVersion="1.36")], [dict(row, warmupIterations=0)],
                        [dict(row, secondaryMetrics={})], [dict(row, threads=4)]):
            with self.subTest(records=records), self.assertRaises(ValueError):
                validate(*records)
        metric = row["secondaryMetrics"]["gc.alloc.rate.norm"]
        for invalid in ([[0, 0]], [[False]], [[-1]], [[float("nan")]], []):
            metric["rawData"] = invalid
            with self.assertRaises(ValueError):
                validate(row)

    def test_standard_evidence_uses_independent_forks_and_gc_samples(self):
        from hot_allocations import evidence
        row = dict(measurement(self.benchmark), params={"artifact": self.identity}, warmupIterations=4,
                   measurementIterations=6, warmupTime="1 s", measurementTime="1 s", forks=3)
        row["primaryMetric"]["rawData"] = [[2.0] * 6] * 3
        row["secondaryMetrics"]["gc.alloc.rate.norm"]["rawData"] = [[n] * 6 for n in (16.0, 20.0, 24.0)]
        result = evidence([row], {self.benchmark: self.site}, self.identity, "standard")[self.site]
        self.assertEqual(20.0, result["bytesPerOp"])
        self.assertEqual(0, result["nsCI95"])
        self.assertAlmostEqual(4.302652729911275 * 4 / 3**0.5, result["bytesCI95"])

    def test_collector_passes_the_classpath_hash_to_the_fork_and_requests_gc(self):
        from unittest.mock import patch
        from benchmark import PROFILES, run_jmh
        with TemporaryDirectory() as work:
            target = Path(work) / "raw.json"
            target.write_text("[]")
            with patch("benchmark.subprocess.run") as launch:
                run_jmh("application.jar", self.benchmark, target, PROFILES["standard"], artifact=self.identity)
            command = launch.call_args.args[0]
            self.assertEqual("artifact=" + self.identity, command[command.index("-p") + 1])
            self.assertEqual("gc", command[command.index("-prof") + 1])
            self.assertIn("^perf\\.HotStatic\\.literalFlag$", command)

    def test_hash_covers_the_ordered_application_harness_and_runtime_classpath(self):
        from hot_allocations import artifact_id
        with TemporaryDirectory() as work:
            jars = [Path(work) / name for name in ("strict.jar", "driver.jar", "runtime.jar")]
            for file in jars:
                file.write_bytes(file.name.encode())
            original = artifact_id(jars)
            self.assertNotEqual(original, artifact_id(jars[::-1]))
            for file in jars:
                file.write_bytes(b"changed")
                self.assertNotEqual(original, artifact_id(jars))
                file.write_bytes(file.name.encode())
