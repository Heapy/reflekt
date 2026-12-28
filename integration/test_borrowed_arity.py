"""The Kotlin ArgumentCount acceptance suite must not accept a preallocated Java Object[]."""
from copy import deepcopy
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
from zipfile import ZipFile

from benchmark_runtime_pair import CLASSES, SIDES, engines, matrix_bytecode, schedule
from compare_budgets import borrowed_rows, decision

SUITE = "arity"
ROUTES = ("full", "lite", "reflekt", "reflektLite")
COUNTS = tuple(map(str, range(11)))


class ArityTest(unittest.TestCase):
    def test_three_value_arguments_must_create_four_slots_at_the_kotlin_call_site(self):
        from arity_checks import instructions, verify_arm
        # javap output at the escape-analysis boundary. Constant pool indices are immaterial.
        text = """0: aload_0
1: getfield #1 // Field method:Lkotlin/reflect/KCallable;
4: invokestatic #2 // Method io/heapy/reflekt/resolution/CallableResolverKt.indexedCallable:(Lkotlin/reflect/KCallable;)Lkotlin/reflect/KCallable;
7: iconst_4
8: anewarray #4 // class java/lang/Object
11: astore_2
12: aload_2
13: iconst_0
14: aload_0
15: getfield #3 // Field target:Lperf/Methods;
18: aastore
"""
        for i in range(1, 4):
            p = 19 + 7 * (i - 1)
            text += (f"{p}: aload_2\n{p+1}: iconst_{i}\n{p+2}: iload_1\n"
                     f"{p+3}: invokestatic #6 // Method java/lang/Integer.valueOf:(I)Ljava/lang/Integer;\n{p+6}: aastore\n")
        text += """40: aload_2
41: invokeinterface #7, 2 // InterfaceMethod kotlin/reflect/KCallable.call:([Ljava/lang/Object;)Ljava/lang/Object;
46: dup
47: ldc #8
49: invokestatic #9 // Method kotlin/jvm/internal/Intrinsics.checkNotNull:(Ljava/lang/Object;Ljava/lang/String;)V
52: checkcast #10 // class java/lang/Integer
55: invokevirtual #11 // Method java/lang/Integer.intValue:()I
58: goto 999"""
        def verify(body):
            verify_arm(list(instructions(body).values()), 3, 999, "after", "reflekt")
        verify(text)
        for old, new in (("iconst_4", "iconst_3"), ("anewarray", "getfield"), ("iconst_2", "iconst_1"),
                         ("iload_1", "iconst_0"), ("target:", "other:"), ("indexedCallable:", "direct:"),
                         ("KCallable.call:", "KCallable.callBy:"), ("aastore", "aastore\n99: invokestatic // Method copyOf")):
            with self.subTest(old=old), self.assertRaises(ValueError):
                verify(text.replace(old, new, 1))

    def test_actual_declaration_must_match_both_inputs_and_every_thread_counter(self):
        from arity_checks import validate_setup
        from benchmark_borrowed import allocation
        owner = "perf.ReflektIndex_abcd$register$2$5"
        lines = f"3 {owner} 1234 4158\n3 {owner} -31 363\n"
        owners = validate_setup(lines, "after", "reflekt", ["3"])
        for bad in (lines.replace("4158", "4157"), lines.replace("-31", "1234"), lines.replace(owner, "wrong"),
                    lines.replace("abcd", "dcba", 1), lines.splitlines()[0]):
            with self.assertRaises(ValueError):
                validate_setup(bad, "after", "reflekt", ["3"])
        mx = f"3 {owner} 4096 0 262144 4096 0 0"
        self.assertEqual(0, allocation(mx, "after", "reflekt", "3", "smoke", owners=owners))
        with self.assertRaises(ValueError):
            allocation(mx.replace("abcd", "dcba"), "after", "reflekt", "3", "smoke", owners=owners)

    def test_existing_kotlin_calls_get_balanced_jvm_pairs_on_both_sides_of_the_threshold(self):
        self.assertEqual("perf.ArgumentCount", CLASSES.get(SUITE))
        from benchmark_runtime_pair import CALL_SHARDS
        from benchmark_borrowed import trials, validate_plan
        shards = CALL_SHARDS[SUITE]
        self.assertCountEqual(COUNTS, [case for group in shards.values() for case in group])
        self.assertTrue(any({"1", "2", "3", "10"} <= set(group) for group in shards.values()))
        self.assertCountEqual(ROUTES, engines(SUITE))
        for cases in shards.values():
            plan = json.loads(json.dumps(list(trials(cases, "standard", suite=SUITE))))
            self.assertEqual(12, len(plan))
            validate_plan(plan, cases, "standard", suite=SUITE)
            previous = {}
            for batch in plan:
                self.assertCountEqual(((e, n) for e in ROUTES for n in cases), ((e, n) for e, n, _ in batch))
                for start in range(0, len(batch), 4):
                    (case, order), = {(n, tuple(keys)) for _, n, keys in batch[start:start + 4]}
                    self.assertCountEqual(SIDES, order)
                    self.assertNotEqual(previous.get(case), order)
                    previous[case] = order
            for bad in (plan[:-1], list(reversed(plan))):
                with self.assertRaises(ValueError):
                    validate_plan(bad, cases, "standard", suite=SUITE)
        for names in ((), ("invoke-11",), ("invoke-arity3",), ("invoke-2",) * 2):
            with self.assertRaises(ValueError):
                schedule(SUITE, "standard", selection=names)

    def test_all_66_checks_need_twelve_complete_measurements_per_engine(self):
        self.assertIn(SUITE, CLASSES)
        observations = {(engine, case): [([10.] * 12, [12.] * 12, [12.] * 12) for _ in SIDES]
                        for engine in ROUTES for case in COUNTS}
        def result(data):
            return decision(borrowed_rows(data, "standard", suite=SUITE), "a", "b", "standard", SUITE)
        self.assertEqual({"met": 66}, result(observations)["counts"])
        for route, n, metric in (("reflekt", "3", 2), ("reflektLite", "10", 1), ("full", "1", 0), ("lite", "2", 0)):
            bad = deepcopy(observations)
            bad[route, n][0][metric].pop()
            with self.assertRaises(ValueError):
                result(bad)
        observations["reflekt", "3"][1][2][:] = [13.] * 12
        observations["reflektLite", "10"][1][1][:] = [12.00001] * 12
        observations["reflekt", "2"][1][0][:] = [11.] * 12
        self.assertEqual({"met": 63, "missed": 3}, result(observations)["counts"])
        with self.assertRaises(ValueError):
            borrowed_rows(observations, "standard")

    def test_probe_driver_and_target_bytes_are_pinned_in_both_generated_variants(self):
        self.assertIn(SUITE, CLASSES)
        with tempfile.TemporaryDirectory() as work:
            path = Path(work) / "classes.jar"
            names = ("ArgumentCount", "AllocationProbe", "ArityProbe", "Methods", "jmh_generated/ArgumentCount_invoke_jmhTest")
            def write(mutant=None):
                with ZipFile(path, "w") as jar:
                    for name in (*names, "Arity"):
                        jar.writestr(f"perf/{name}.class", b"modified" if name == mutant else b"original")
            for engine in ROUTES:
                write()
                reference = matrix_bytecode(str(path), SUITE, engine)
                for name in names:
                    write(name)
                    self.assertNotEqual(reference, matrix_bytecode(str(path), SUITE, engine))

    def test_check_only_does_not_run_jmh_or_allocation_counters(self):
        from benchmark_borrowed import main
        self.assertIn(SUITE, CLASSES)
        with tempfile.TemporaryDirectory() as work:
            args = ["driver", "--baseline", "before", "--output", work, "--suite", SUITE, "--check"]
            with patch("sys.argv", args), patch("benchmark_borrowed.inputs", return_value={"dirty": False}), \
                    patch("benchmark_borrowed.consumer"), patch("benchmark_borrowed.verify_files"), \
                    patch("benchmark_borrowed.prepare", return_value=({}, {}, {})) as prepare, \
                    patch("benchmark_borrowed.subprocess.check_output", return_value="JDK"), \
                    patch("benchmark_borrowed.measure") as run:
                main()
            run.assert_not_called()
            self.assertCountEqual(COUNTS, prepare.call_args.args[-1])
            report = json.loads((Path(work) / "inputs.json").read_text())
            self.assertEqual(SUITE, report["suite"])
            self.assertEqual([], report["plan"])
            self.assertTrue((Path(work) / "after" / SUITE).is_dir())
