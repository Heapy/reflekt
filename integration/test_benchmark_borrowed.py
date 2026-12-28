import json
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch
from zipfile import ZipFile

from benchmark import JAVA
from benchmark_runtime_pair import CLASSES, ORIGINAL, SIDES, engines, matrix_bytecode, schedule

ARITIES = [f"arity{n}" for n in range(11)]
SPECIAL = [case + suffix for case in ("bounded", "nullable", "nullBound", "exactLong", "widen", "vararg")
           for suffix in ("", "More")]
ENGINES = ("full", "lite", "reflekt", "reflektLite")


class BorrowedTest(unittest.TestCase):
    def setUp(self):
        area = tempfile.TemporaryDirectory()
        self.addCleanup(area.cleanup)
        self.folder = Path(area.name)

    def test_all_shapes_use_twelve_balanced_pairs_and_no_full_fallback(self):
        self.assertIn("borrowed", CLASSES, "Metadata and receiver lookup omit Java's borrowed KCallable.call")
        from benchmark_borrowed import SHARDS
        self.assertCountEqual(ARITIES + SPECIAL, [case for group in SHARDS.values() for case in group])
        self.assertCountEqual(ENGINES, engines("borrowed"))
        for cases in (ARITIES + SPECIAL, *SHARDS.values()):
            selection = tuple(f"invoke-{case}" for case in cases)
            plan = schedule("borrowed", "standard", selection=selection)
            self.assertEqual([], plan["cold"])
            self.assertEqual(12, len(plan["warm"]))
            previous = {}
            for batch in plan["warm"]:
                self.assertCountEqual(((engine, name) for name in selection for engine in ENGINES),
                                      ((engine, name) for engine, name, _ in batch))
                for start in range(0, len(batch), len(ENGINES)):
                    cohort = {(name, first) for _, name, first in batch[start:start + len(ENGINES)]}
                    (name, first), = cohort
                    self.assertNotEqual(first, previous.get(name))
                    previous[name] = first
        for bad in ((), ("invoke-arity11",), ("invoke-widen",) * 2, ("findAndInvoke-1",)):
            with self.subTest(bad=bad), self.assertRaises(ValueError):
                schedule("borrowed", "standard", selection=bad)

    def test_java_invoke_passes_exactly_the_borrowed_array(self):
        from borrowed_checks import verify_call
        code = """public int invoke();
  0: aload_0
  1: getfield #2 // Field method:Lkotlin/reflect/KCallable;
  4: aload_0
  5: getfield #3 // Field arguments:[Ljava/lang/Object;
  8: invokeinterface #4, 2 // InterfaceMethod kotlin/reflect/KCallable.call:([Ljava/lang/Object;)Ljava/lang/Object;
 13: checkcast #5 // class java/lang/Integer
 16: invokevirtual #6 // Method java/lang/Integer.intValue:()I
 19: ireturn
"""
        verify_call(code, "reflekt")
        verify_call(code.replace("kotlin/reflect/", "kotlinx/reflect/lite/"), "lite")
        for mutant in (code.replace("8: ", "7: invokevirtual #7 // Method clone\n8: "),
                       code.replace("arguments:", "scratch:"), code.replace("call:", "callBy:"),
                       code.replace("kotlin/reflect/", "kotlinx/reflect/lite/"),
                       code.replace("8: ", "7: invokestatic #8 // Method Arrays.copyOf\n8: ")):
            with self.subTest(mutant=mutant), self.assertRaises(ValueError):
                verify_call(mutant, "reflekt")

    def test_only_exact_original_widen_failure_has_no_baseline(self):
        from borrowed_checks import unsupported, verify_failure
        top = ('Exception in thread "main" java.lang.ClassCastException: class java.lang.Short cannot be cast '
               'to class java.lang.Long\n'
               '\tat perf.ReflektIndex_12af.register$lambda$1$15(BorrowedTarget.kt)\n'
               '\tat io.heapy.reflekt.GeneratedFunction.call(Details.kt:147)\n')
        end = '\tat perf.Borrowed.invoke(Borrowed.java:80)\n'
        verify_failure(1, top + end, "reflekt")
        verify_failure(1, top + '\tat io.heapy.reflekt.CallableAdapter.call(Lite.kt:213)\n' + end, "reflektLite")
        for status, trace, engine in ((0, top + end, "reflekt"), (1, top + end, "reflektLite"),
                                      (1, top.replace("java.lang.Short", "java.lang.Byte") + end, "reflekt"),
                                      (1, top.replace("ReflektIndex", "ThirdParty") + end, "reflekt"),
                                      (1, "compiler error", "reflekt")):
            with self.subTest(trace=trace), self.assertRaises(ValueError):
                verify_failure(status, trace, engine)
        actual = {(key, engine, case) for key in ("before", "after") for engine in ENGINES
                  for case in ARITIES + SPECIAL if unsupported(key, engine, case)}
        self.assertEqual({("before", engine, case) for engine in ("reflekt", "reflektLite")
                          for case in ("widen", "widenMore")}, actual)

    def test_raw_arguments_and_implementation_match_the_named_workload(self):
        from borrowed_checks import validate_setup
        proof = ("widenMore io.heapy.reflekt.invocation.GeneratedFunction perf.BorrowedTarget "
                 "java.lang.Integer java.lang.Integer java.lang.Short\n")
        validate_setup(proof + proof, "after", "reflekt", ("widenMore",))
        for mutant in (proof.replace("Short", "Long") + proof, proof + proof.replace("Integer ", "", 1),
                       proof.replace("GeneratedFunction", "FunctionAdapter") * 2, proof.replace("widenMore", "widen") * 2,
                       proof, proof * 3):
            with self.subTest(mutant=mutant), self.assertRaises(ValueError):
                validate_setup(mutant, "after", "reflekt", ("widenMore",))

    def test_no_timing_for_dirty_checkout(self):
        from benchmark_borrowed import main
        args = ["borrowed", "--baseline", "before", "--output", str(self.folder)]
        with patch("sys.argv", args), patch("benchmark_borrowed.inputs", return_value={"dirty": True}), \
                patch("benchmark_borrowed.measure") as run, self.assertRaisesRegex(ValueError, "clean"):
            main()
        run.assert_not_called()

    def test_only_the_original_snapshot_gets_the_pre_split_route(self):
        from benchmark_borrowed import install
        info = {"before": {"revision": "0" * 40, "published": {"runtime": {}}},
                "after": {"published": {"reflekt-core": {}}}}
        with self.assertRaisesRegex(ValueError, ORIGINAL):
            install({}, info)

    def test_probe_and_target_are_pinned_even_for_generated_code(self):
        with ZipFile(self.folder / "before.jar", "w") as jar:
            for name in ("Borrowed", "BorrowedTarget", "AllocationProbe", "jmh_generated/Borrowed_invoke_jmhTest"):
                jar.writestr(f"perf/{name}.class", name)
        path = self.folder / "before.jar"
        for engine in ENGINES:
            base = matrix_bytecode(str(path), "borrowed", engine)
            for name in ("Borrowed", "BorrowedTarget", "AllocationProbe", "jmh_generated/Borrowed_invoke_jmhTest"):
                changed = self.folder / "after.jar"
                with ZipFile(path) as old, ZipFile(changed, "w") as jar:
                    for entry in old.namelist():
                        jar.writestr(entry, b"mutant" if entry == f"perf/{name}.class" else old.read(entry))
                self.assertNotEqual(base, matrix_bytecode(str(changed), "borrowed", engine))

    def test_check_only_builds_and_verifies_without_any_measurements(self):
        from benchmark_borrowed import CASES, main
        args = ["borrowed", "--baseline", "before", "--output", str(self.folder), "--check"]
        with patch("sys.argv", args), patch("benchmark_borrowed.inputs", return_value={"dirty": False}), \
                patch("benchmark_borrowed.consumer"), patch("benchmark_borrowed.verify_files") as verify, \
                patch("benchmark_borrowed.prepare", return_value=({}, {}, {})) as prepare, \
                patch("benchmark_borrowed.subprocess.check_output", return_value="JDK"), \
                patch("benchmark_borrowed.measure") as run:
            main()
        self.assertEqual(CASES, prepare.call_args.args[-1])
        verify.assert_called_once()
        run.assert_not_called()
        self.assertEqual([], json.loads((self.folder / "inputs.json").read_text())["plan"])

    def test_thread_counters_reject_wrong_identity_size_or_failed_controls(self):
        from benchmark_borrowed import allocation
        raw = "arity3 io.heapy.reflekt.invocation.GeneratedFunction 4096 0 262144 4096 12288 4096"
        self.assertEqual(2, allocation(raw, "after", "reflekt", "arity3", "smoke"))
        for mutant in (raw.replace("arity3", "arity2"), raw.replace(".invocation.", "."),
                       raw.replace("4096 12288", "2048 12288"), raw.replace(" 0 ", " 1 "),
                       raw.replace("262144", "32"), raw.rsplit(" ", 1)[0]):
            with self.subTest(mutant=mutant), self.assertRaises(ValueError):
                allocation(mutant, "after", "reflekt", "arity3", "smoke")

    def test_both_measurements_pair_simultaneously_and_reject_forged_legacy_samples(self):
        from benchmark_borrowed import measure, samples, summarize, trials
        from borrowed_checks import handle
        cases = ("widenMore", "exactLongMore")
        folders = {key: self.folder / key for key in SIDES}
        paths = {key: {engine: f"{key} {engine}" for engine in ENGINES} for key in SIDES}
        order = []

        def jmh(cp, target, out, settings, *, count):
            self.assertEqual("perf.Borrowed.invoke", target)
            self.assertEqual((1, 4, 6, "1s"), settings[:4])
            order.append(("jmh", cp, count))
            entry = dict(benchmark=target, mode="avgt", forks=1, threads=1, jvmArgs=JAVA[1:], jmhVersion="1.37",
                         warmupIterations=4, measurementIterations=6, warmupBatchSize=1, measurementBatchSize=1,
                         warmupTime="1 s", measurementTime="1 s", params={"count": count},
                         primaryMetric={"rawData": [[10 if cp.startswith("before") else 12] * 6], "scoreUnit": "ns/op"},
                         secondaryMetrics={"gc.alloc.rate.norm": {"rawData": [[1] * 6], "scoreUnit": "B/op"}})
            out.write_text(json.dumps([entry]))
            return [entry]

        def mx(cmd, **kwargs):
            cp, driver, case, count, warmups, batches = cmd[-6:]
            self.assertEqual(("perf.Borrowed", "262144", "8", "6"), (driver, count, warmups, batches))
            order.append(("mx", cp, case))
            return f"{case} {handle(*cp.split())} 4096 0 262144 262144 0 0 0 0 0 0\n"

        plan = list(trials(cases, "standard"))
        with patch("benchmark_borrowed.run_jmh", side_effect=jmh), \
                patch("benchmark_borrowed.subprocess.check_output", side_effect=mx):
            measure(paths, folders, plan, "standard")
        self.assertEqual(12 * 2 * (8 + 6), len(order))
        self.assertEqual([(probe, paths[key][engine], case) for batch in plan for engine, case, keys in batch
                          for probe in ("jmh", "mx") for key in (keys if probe == "jmh" else reversed(keys))], order)
        summarize(self.folder, folders, {"after": {"revision": "sha"}}, cases, "standard")
        report = (self.folder / "summary.md").read_text()
        self.assertIn("| widenMore | reflekt | unsupported → 12 |", report)
        self.assertIn("| widenMore | full | 10 → 12 [+2, +2] |", report)
        self.assertIn("| exactLongMore | reflektLite | 10 → 12 [+2, +2] |", report)
        fork = folders["before"] / "forks/0"
        (fork / "reflekt-invoke-widenMore.json").write_text("[]")
        with self.assertRaisesRegex(ValueError, "unsupported"):
            samples(folders["before"], "before", "reflekt", "widenMore", "standard")
        sample = fork / "full-invoke-widenMore.json"
        sample.write_text(sample.read_text().replace("widenMore", "exactLongMore"))
        with self.assertRaisesRegex(ValueError, "JMH settings"):
            samples(folders["before"], "before", "full", "widenMore", "standard")
