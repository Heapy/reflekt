import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
from zipfile import ZipFile

import runtime_stress as stress


def control_log(kind):
    count = 4096 if kind == "receiver" else 8
    return (f"control {kind} retainedIndex=0 reclaimed={count}\n"
            f'Exception in thread "main" java.lang.IllegalStateException: retention {kind} live=1 '
            f'enqueued={count - 1} expected={count}\n\tat stress.Pending.await(Pressure.kt:20)\n'
            '\tat stress.RetentionKt.control(Retention.kt:50)\n'
            '\tat stress.RetentionKt.main(Retention.kt:60)')


class StressResultsTest(unittest.TestCase):
    def test_lincheck_requires_all_scenarios_in_both_modes(self):
        cases = "".join(f"= Scenario {i} / 23 =\n" for i in range(1, 24))
        report = cases + "lincheck model passed\n" + cases + "lincheck stress passed\n"
        self.assertEqual(stress.check_lincheck(report)["scenarios"], 46)
        for bad in (report.replace("model", "stress"), report.replace("23 / 23", "2 / 23", 1), cases,
                    cases + cases + "lincheck model passed\nlincheck stress passed\n"):
            with self.subTest(bad=bad), self.assertRaises(ValueError):
                stress.check_lincheck(bad)

    def test_jcstress_requires_final_clean_forks_and_observed_legal_states(self):
        status = "(Results: 8 planned; 8 passed, 0 failed, 0 soft errs, 0 hard errs)\n"
        results = (
            "RUN RESULTS:\n"
            ".......... [OK] stress.AccessVisibility\n  0, 42  1,023  100.00%  Acceptable\n"
            ".......... [OK] stress.CachePublication\n  -1, 42  42  100.00%  Acceptable\n"
            ".......... [OK] stress.MemberPublication\n  42, 42, 1  100  100.00%  Acceptable\n"
            ".......... [OK] stress.InheritedPublication\n  42, 42, 1  100  100.00%  Acceptable\n"
            ".......... [OK] stress.RetainedPublication\n  42, 42, 1  100  100.00%  Acceptable\n"
        )
        report = status + results
        observed = stress.check_jcstress(report)
        self.assertEqual(observed["AccessVisibility"], {"0, 42": 1023, "42, 42": 0})
        self.assertEqual(observed["CachePublication"], {"-1, 42": 42, "42, 42": 0})
        both = report.replace("100.00%  Acceptable", "99.99%  Acceptable\n  42, 42  1  0.01%  Acceptable", 1)
        self.assertEqual(stress.check_jcstress(both)["AccessVisibility"], {"0, 42": 1023, "42, 42": 1})
        for altered in ("0, 42  1  0.01%  Acceptable", "42, 42  1,,9  0.01%  Acceptable"):
            with self.subTest(altered=altered), self.assertRaises(ValueError):
                stress.check_jcstress(both.replace("42, 42  1  0.01%  Acceptable", altered))
        for bad in (report.replace("8 passed", "6 passed"), status + status.replace("0 failed", "1 failed") + results,
                    report.replace("MemberPublication", "CachePublication"),
                    report.replace("42, 42, 1", "-2, -2, 1"), report.partition(".......... [OK] stress.Inherited")[0], report.replace("1,023", "0"),
                    report.replace("Acceptable", "Forbidden", 1), report.replace("-1, 42", "-1, 0"), status,
                    report + "  -2, -2, 1  1  <0.01%  Forbidden\n",
                    report.replace("42, 42, 1  100", "42, 42, 1  missing", 1),
                    report.partition(".......... [OK] stress.Retained")[0]):
            with self.subTest(bad=bad), self.assertRaises(ValueError):
                stress.check_jcstress(bad)

    def test_ordered_actors_have_both_before_and_after_witnesses(self):
        rows = ["ordered AccessVisibility 0, 42", "ordered AccessVisibility 42, 42",
                "ordered CachePublication -1, 42", "ordered CachePublication 42, 42"]
        self.assertEqual(stress.check_ordered("\n".join(rows)), 4)
        for edited in (rows[:-1], rows + rows[:1], rows[:-1] + rows[:1], rows[1:] + ["ordered AccessVisibility 0, 0"]):
            with self.subTest(rows=edited), self.assertRaises(ValueError):
                stress.check_ordered("\n".join(edited))

    def test_retention_rejects_missing_windows_and_drift_after_warmup(self):
        def result(growth=0, step=0, limit=1_200):
            return "".join(f"window {i} receivers={i * 50_000} loaders={i * 50} owners={i * 50} "
                           f"unloaded={min(limit, i * 60)} heap={2**21 + step * i + (growth if i > 15 else 0)}\n"
                           for i in range(1, 21)) + "retention passed\n"
        data = result(512 * 1024)
        summary = stress.check_heap(data)
        self.assertEqual(summary["median_growth_bytes"], 512 * 1024)
        self.assertEqual((1_000_000, 1_000, 1_000), (summary["receivers"], summary["loaders"], summary["owners"]))
        self.assertEqual(1_200, summary["unloaded_classes"][-1])
        self.assertEqual(0, stress.check_heap(result())["median_growth_bytes"])
        self.assertLess(stress.check_heap(result(step=-200))["median_growth_bytes"], 0)
        for step in (8, 50_000):
            with self.subTest(step=step), self.assertRaisesRegex(ValueError, "every"):
                stress.check_heap(result(step=step))
        for bad in (result(512 * 1024 + 1), data.replace("loaders=1000", "loaders=900"),
                    data.replace("owners=1000", "owners=999"), data.replace("unloaded=600 ", "unloaded=1 "),
                    data.replace("window 1 ", ""), data.replace("retention passed", ""),
                    data + "retention passed\n", data + "window forged\n",
                    data + 'Exception in thread "worker" java.lang.OutOfMemoryError\n',
                    data.replace("unloaded=", "unloaded=0 extra="),
                    result(limit=999)):
            with self.subTest(bad=bad), self.assertRaises(ValueError):
                stress.check_heap(bad)

    def test_retention_replays_with_the_same_vm_and_preserves_a_failed_check(self):
        memory = ["-cp", "host", "stress.RetentionKt", "child.jar"]
        kinds = ("loader", "receiver", "lite")
        controls = [control_log(kind) for kind in kinds]
        with patch.object(stress, "run", side_effect=[*controls, "incomplete", "", ""]) as run:
            with self.assertRaisesRegex(ValueError, "Incomplete retention workload"):
                stress.retention(Path("logs"), memory)
        calls = [(call.args[1], call.args[2], call.kwargs.get("expected", 0)) for call in run.call_args_list]
        self.assertNotIn("-Xbatch", stress.HOST_VM)
        host = ["java", *stress.HOST_VM, "-Xbatch"]
        self.assertEqual(calls, [
            *(("retain-" + kind, [*host, *memory, kind], 1) for kind in kinds),
            ("retention", [*host, *memory], 0),
            ("diagnostics", [*host, *stress.DIAGNOSTICS, *memory], 0),
            ("jfr-summary", ["jfr", "summary", "retention.jfr"], 0),
        ])

    def test_only_the_deliberately_retained_reference_can_fail_a_control(self):
        released = "control receiver retainedIndex=0 reclaimed=4096\n"
        log = control_log("receiver")
        stress.check_control("receiver", log)
        for kind in ("loader", "lite"):
            stress.check_control(kind, control_log(kind))
            with self.assertRaises(ValueError):
                stress.check_control(kind, log)
        for bad in (log.replace("4095", "4094"), log.replace("live=1", "live=2"), "OutOfMemoryError",
                    log.removeprefix(released), released + log, log.replace("retainedIndex=0", "retainedIndex=1"),
                    log.replace("reclaimed=4096", "reclaimed=4095"), log + "\nretention passed",
                    log.replace("stress.Pending.await", "other.Method"),
                    log.replace("stress.RetentionKt.control", "other.Method"),
                    log + '\nException in thread "worker" java.lang.OutOfMemoryError'):
            with self.subTest(bad=bad), self.assertRaises(ValueError):
                stress.check_control("receiver", bad)

    def test_payload_and_full_stay_out_of_the_host_even_under_another_filename(self):
        with tempfile.TemporaryDirectory() as folder:
            payload = Path(folder) / "child.jar"
            host = Path(folder) / "host.jar"
            with ZipFile(payload, "w") as jar:
                jar.writestr("payload/Owner.class", b"")
                jar.writestr("META-INF/services/io.heapy.reflekt.index.ReflektIndex", b"")
            with ZipFile(host, "w"):
                pass
            stress.check_classpath(str(host), payload)
            with self.assertRaises(ValueError):
                stress.check_classpath(str(host) + os.pathsep + str(payload), payload)
            for entry in ("kotlin/reflect/full/KClasses.class", "META-INF/services/io.heapy.reflekt.platform.PlatformFallback"):
                with ZipFile(host, "w") as jar:
                    jar.writestr(entry, b"")
                with self.assertRaises(ValueError):
                    stress.check_classpath(str(host), payload)

    def test_only_the_actual_consumer_can_witness_a_rewrite(self):
        code = "".join(
            f"public final class stress.{owner} {{\n"
            + "".join(f"  // Method io/heapy/reflekt/runtime/Calls.{name}:()\n" for name in methods)
            + "}\n"
            for owner, methods in stress.REWRITES.items()
        )
        stress.check_bytecode(code)
        with self.assertRaisesRegex(ValueError, "RetentionKt"):
            stress.check_bytecode(code.replace("indexedCallable:", "discarded:", 1))
