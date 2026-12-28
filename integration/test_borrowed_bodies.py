import unittest

from benchmark_borrowed import trials
from benchmark_runtime_pair import CALL_SHARDS
from compare_budgets import borrowed_rows, decision


class BodyCallsTest(unittest.TestCase):
    def test_setup_requires_real_declarations_and_immediate_validation_on_both_adapters(self):
        from body_checks import validate_setup
        for engine, owner in (("reflekt", "io.heapy.reflekt.invocation.GeneratedFunction"),
                              ("reflektLite", "io.heapy.reflekt.lite.FunctionAdapter")):
            data = f"""javaCtor10 {owner} <init> 10 false false 1234 68200 false io.heapy.reflekt.invocation.ArgumentBinderKt.validateArguments
javaCtor10 {owner} <init> 10 false false -31 -1375 false io.heapy.reflekt.invocation.ArgumentBinderKt.validateArguments
kotlinDefault3 {owner} default3 4 true false 1234 11143 true io.heapy.reflekt.invocation.ArgumentBinderKt.validateArguments
kotlinDefault3 {owner} default3 4 true false -31 -242 true io.heapy.reflekt.invocation.ArgumentBinderKt.validateArguments
kotlinChecked3 {owner} checked3 4 false true 1234 11143 true perf.ReflektIndex_12ab.register$lambda$1$1
kotlinChecked3 {owner} checked3 4 false true -31 -242 true perf.ReflektIndex_12ab.register$lambda$1$1"""
            cases = ("javaCtor10", "kotlinDefault3", "kotlinChecked3")
            self.assertEqual(dict.fromkeys(cases, owner), validate_setup(data, "after", engine, cases))
            for old, new in (("true false", "true true"), ("true false", "false false"),
                             ("false true", "false false"), ("10 false", "4 false"),
                             ("BinderKt.validateArguments", "BinderKt.failure"), ("ReflektIndex", "WrongIndex"),
                             ("true perf.", "false perf."), ("11143", "1234"), (owner, "kotlin.reflect.KCallable")):
                with self.subTest(engine=engine, old=old), self.assertRaises(ValueError):
                    validate_setup(data.replace(old, new, 1), "after", engine, cases)

    def test_java_and_kotlin_call_sites_cannot_be_swapped_or_copy_arguments(self):
        from body_checks import verify_driver
        code = """0: aload_0
1: getfield #1 // Field fresh:Z
4: ifeq 21
7: aload_0
8: getfield #2 // Field route:Lperf/BodyRoute;
11: aload_0
12: getfield #3 // Field input:I
15: invokevirtual #4 // Method perf/BodyRoute.fresh:(I)Ljava/lang/Object;
18: goto 34
21: aload_0
22: getfield #5 // Field method:Lkotlin/reflect/KCallable;
25: aload_0
26: getfield #6 // Field arguments:[Ljava/lang/Object;
29: invokeinterface #7 // InterfaceMethod kotlin/reflect/KCallable.call:([Ljava/lang/Object;)Ljava/lang/Object;
34: areturn"""
        verify_driver(code, "reflekt")
        for old, new in (("ifeq", "ifne"), ("ifeq 21", "ifeq 7"), ("29:", "28: invokestatic #8 // Method Arrays.copyOf\n29:"),
                         ("call:", "callBy:"), ("BodyRoute.fresh:", "BodyRoute.borrowed:"), ("arguments:", "other:")):
            with self.subTest(op=old), self.assertRaises(ValueError):
                verify_driver(code.replace(old, new), "reflekt")

    def test_explicit_constructor_and_default_calls_are_independent_paired_budgets(self):
        shapes = ("Ctor4", "Ctor10", "Default3", "Checked3")
        expected = {key: tuple(key + case for case in shapes) for key in ("java", "kotlin")}
        self.assertEqual(expected, CALL_SHARDS.get("bodies"))
        data = {}
        for cases in expected.values():
            rounds = list(trials(cases, "standard", suite="bodies"))
            self.assertEqual(12, len(rounds))
            for engine in ("full", "lite", "reflekt", "reflektLite"):
                for case in cases:
                    keys = [order for batch in rounds for e, c, order in batch if (e, c) == (engine, case)]
                    self.assertEqual(6, keys.count(["before", "after"]))
                    self.assertEqual(6, keys.count(["after", "before"]))
                    data[engine, case] = [([10.] * 12, [12.] * 12, [12.] * 12) for _ in range(2)]

        def outcome():
            rows = borrowed_rows(data, "standard", suite="bodies")
            return decision(rows, "a", "b", "standard", "bodies")

        self.assertTrue(outcome()["met"])
        self.assertEqual(48, outcome()["checked"])
        data["reflekt", "javaCtor4"][1][0][:] = [11.] * 12
        data["reflektLite", "kotlinDefault3"][1][1][:] = [12.000001] * 12
        data["reflekt", "javaCtor10"][1][2][:] = [13.] * 12
        self.assertEqual({"met": 45, "missed": 3}, outcome()["counts"])
        del data["full", "kotlinChecked3"]
        with self.assertRaises(ValueError):
            outcome()
