from pathlib import Path
import unittest
import warnings

from bytecode_partitions import long_names, validate
from classfiles import Report
from verify_bytecode import allocations, pair_body, strict_calls, triple_bodies


class BytecodeTest(unittest.TestCase):
    def test_pair_bootstrap_reaches_the_scalar_target_once_without_an_argument_array(self):
        owner = "golden/ReflektIndex_12"
        entry = owner + ".register()V"
        shape = "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;"
        method = owner + ".body" + shape
        indy = ("INDY", entry, "invokePair", "()Lio/heapy/reflekt/invocation/PairInvoker;")
        bootstrap = ("HANDLE", entry, "6", "java/lang/invoke/LambdaMetafactory", "metafactory", "(...)")
        target = ("HANDLE", entry, "6", owner, "body", shape)
        dispatch = ("CALL", method, "INVOKEVIRTUAL", "golden/Target", "plus", "(I)I")
        pair_body(Report((indy, bootstrap, target, dispatch)))
        for broken in (
            (), (indy, bootstrap), (indy, bootstrap, target),
            (indy, bootstrap, target, dispatch, dispatch),
            (indy, bootstrap, target, dispatch, ("ALLOC", method, "ANEWARRAY", "java/lang/Object")),
            (indy, bootstrap, (*target[:-1], "([Ljava/lang/Object;)Ljava/lang/Object;"), dispatch),
            (indy, bootstrap, (target[0], "other", *target[2:]), dispatch),
            (indy, bootstrap, target, dispatch, indy, bootstrap, target),
            (indy, target, bootstrap, dispatch),
        ):
            with self.subTest(rows=broken), self.assertRaises(ValueError):
                pair_body(Report(broken))


    def test_checked_triples_keep_both_targets_and_allocate_only_on_rejection(self):
        owner = "golden/ReflektIndex_12"
        site = owner + ".register()V"
        shape = "(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;"

        def body(name, target, token):
            method = owner + "." + name + shape
            return (
                ("INDY", site, "invokeTriple", "()Lio/heapy/reflekt/invocation/TripleInvoker;"),
                ("HANDLE", site, "6", "java/lang/invoke/LambdaMetafactory", "metafactory", "(...)"),
                ("HANDLE", site, "6", owner, name, shape),
                ("ALLOC", method, "NEW", "java/lang/IllegalArgumentException"),
                ("CALL", method, "INVOKESTATIC", "golden/DynamicKt", target, f"(L{token};Lgolden/Target;I)I"),
            )

        full = body("a", "findAndInvoke", "kotlin/reflect/KClass")
        lite = body("b", "liteInvoke", "kotlinx/reflect/lite/KClass")
        triple_bodies(Report(lite + full))
        for invalid in (
            full, full + full, full + lite[:-1], full + lite + (lite[-1],),
            full + body("b", "liteInvoke", "kotlin/reflect/KClass"),
            full + lite + (("ALLOC", lite[-1][1], "ANEWARRAY", "java/lang/Object"),),
        ):
            with self.subTest(rows=invalid), self.assertRaises(ValueError):
                triple_bodies(Report(invalid))

    def test_strict_checks_calls_and_hidden_handles_by_exact_descriptor(self):
        for kind in ("CALL", "HANDLE"):
            for owner, name, desc in (
                    ("java/lang/Class", "getDeclaredMethods", "()[Ljava/lang/reflect/Method;"),
                    ("kotlin/reflect/KProperty1", "getName", "(I)Ljava/lang/String;"),
                    ("kotlinx/reflect/lite/KClass", "getMembers", "()Ljava/util/Collection;")):
                with self.subTest(kind=kind, owner=owner), self.assertRaisesRegex(ValueError, "Unexpected STRICT"):
                    strict_calls(Report(((kind, "example", "6", owner, name, desc),)))
        with self.assertRaisesRegex(ValueError, "Stale STRICT"):
            strict_calls(Report(()))

    def test_hot_path_allocation_boxing_and_indy_are_not_free(self):
        methods = [("METHOD", "golden/StaticKt", "literalFlag", "()Z", "0", "2"),
                   ("METHOD", "golden/StaticKt", "liteFlag", "()Z", "0", "2"),
                   ("METHOD", "golden/StaticKt", "literalProperty", "(I)Ljava/lang/String;", "0", "2")]
        site = "golden/StaticKt.liteFlag()Z"
        self.assertEqual(allocations(Report(tuple(methods)), "strict")[site], [])
        for event in (("ALLOC", site, "NEW", "example/Value"),
                      ("ALLOC", site, "ANEWARRAY", "java/lang/Object"),
                      ("INDY", site, "invoke", "()Ljava/lang/Runnable;"),
                      ("CALL", site, "INVOKESTATIC", "java/lang/Integer", "valueOf", "(I)Ljava/lang/Integer;"),
                      ("CALL", site, "INVOKESTATIC", "example/Id", "box-impl", "(I)Lexample/Id;")):
            with self.subTest(event=event), self.assertRaisesRegex(ValueError, "Changed allocation sites"):
                allocations(Report((*methods, event)), "strict")
        with self.assertRaisesRegex(ValueError, "Missing hot path"):
            allocations(Report(tuple(methods[:-1])), "strict")

    def test_static_reference_guards_run_before_any_conversion_or_branch(self):
        from verify_bytecode import static_guards
        owner = "golden/DynamicKt"
        start = "access$$reflekt$initialize"
        targets = ("findAndInvoke", "findAndConstruct", "liteInvoke", "liteType", "literalCall")
        rows = [("CALL", owner + "." + start + "()V", "INVOKESTATIC", owner, "$reflekt$initialize", "()V")]
        for i, method in enumerate(targets):
            site = f"golden/ReflektIndex_ab$register${i}.invoke(Ljava/lang/Object;)Ljava/lang/Object;"
            rows.extend([("CALL", site, "INVOKESTATIC", owner, start, "()V"),
                         ("TYPE", site, "CHECKCAST", "java/lang/Integer"),
                         ("CALL", site, "INVOKESTATIC", owner, method, "(I)I")])
        static_guards(Report(tuple(rows)))
        for mutant in (rows[1:], rows[:-3], rows[:1] + rows[2:], rows[:1] + [rows[2], rows[1]] + rows[3:],
                       rows + rows[-3:], rows[:-1] + [(*rows[-1][:-2], targets[0], "(I)I")]):
            with self.assertRaisesRegex(ValueError, "initialization"):
                static_guards(Report(tuple(mutant)))

    def test_synthetic_counts_are_checked_per_source_even_when_the_jar_total_is_unchanged(self):
        from verify_bytecode import synthetic_inventory
        classes, sources = [], []
        for source, prefix, count in (("Static.kt", "StaticKt", 3), ("Static.kt", "ReflektIndex_a", 16),
                                      ("Dynamic.kt", "ReflektIndex_b", 14)):
            for idx in range(count):
                owner = f"golden/{prefix}${idx}"
                classes.append(("CLASS", owner, "4144", "32"))
                sources.append(("SOURCE", owner, source))
        actual = synthetic_inventory(Report(tuple(classes + sources)), "report")
        self.assertEqual({"Static.kt": {"index": 16, "fixture": 3},
                          "Dynamic.kt": {"index": 14, "fixture": 0}}, actual)
        for bad in (sources[:-1], [*sources, sources[-1]], [*sources[:-1], (*sources[-1][:2], "Static.kt")],
                    [*sources[:-1], (*sources[-1][:2], "-")]):
            with self.assertRaises(ValueError):
                synthetic_inventory(Report(tuple(classes + bad)), "report")

    def test_reject_partial_output_and_missing_provider(self):
        for text in ("", "JAR\ta.jar\t1\n", "METHOD\ta\nJAR\ta.jar\t1\n",
                     "CLASS\tfoo\t0\t10\nCLASS\tfoo\t0\t10\nJAR\ta.jar\t2\n"):
            with self.assertRaises(ValueError):
                Report.parse(text, "consumer", [Path("a.jar")])
        with self.assertRaisesRegex(ValueError, "No generated"):
            Report((("CLASS", "foo", "0", "10"),)).limits()
        with self.assertRaisesRegex(ValueError, "c95"):
            validate(Report(()))

    def test_early_warnings_include_both_boundaries_and_ignore_user_code(self):
        for offset in (-1, 0, 1):
            for prefix in ("ReflektIndex_", "ReflektDirectory_"):
                owner = f"example/{prefix}one"
                data = Report((("CLASS", owner, "0", str(50000 + offset)),
                               ("METHOD", owner, "register", "()V", "0", str(49152 + offset)),
                               ("CLASS", "User", "0", "60000"),
                               ("METHOD", "User", "entry", "()V", "0", "60000")))
                with warnings.catch_warnings(record=True) as seen:
                    warnings.simplefilter("always")
                    self.assertEqual(data.limits(), {"maxGeneratedCodeBytes": 49152 + offset,
                                                     "maxGeneratedPoolSlots": 50000 + offset})
                self.assertEqual(len(seen), 0 if offset < 0 else 2)
                for warning in seen:
                    self.assertIn(owner, str(warning.message))

    def test_qualified_name_boundary_counts_separators(self):
        for size in (20999, 21000, 21001):
            package = f"limits.n{size}"
            names = long_names(package, size)
            self.assertEqual(len(set(names)), 96)
            self.assertEqual(len("\n".join(f"{package}.{name}" for name in names)), size)


if __name__ == "__main__":
    unittest.main()
