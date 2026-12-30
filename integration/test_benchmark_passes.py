import unittest
from pathlib import Path
import re
import tempfile
from unittest.mock import patch

from benchmark_passes import CONTROL, PASSES, main, operations, verify_code, verify_lite, verify_object_instance


def provider_calls(*names):
    return b"".join(b"\x01" + len(name).to_bytes(2, "big") + name.encode() for name in names)


def lite_fixture(folded, fused):
    literal = ("0: iconst_1" if folded else
               "0: ldc #4 // class lite/Item\n"
               "2: invokestatic #6 // Method io/heapy/reflekt/lite/LiteKt.liteClass:(Ljava/lang/Class;)Lkotlinx/reflect/lite/KClass;\n"
               "5: invokeinterface #8, 1 // InterfaceMethod kotlinx/reflect/lite/KClass.isData:()Z")
    member = ("3: invokestatic #11 // Method io/heapy/reflekt/lite/LiteKt.liteSingleMember:" if fused else
              "3: invokeinterface #12, 1 // InterfaceMethod kotlinx/reflect/lite/KClass.getMembers:")
    return (f"public final class lite.ExampleKt {{\n  public static final boolean literal();\n    Code:\n"
            f"       {literal}\n      10: ireturn\n\n  public static final void main();\n    Code:\n       {member}\n}}\n")


def object_fixture(direct):
    field = "getstatic #7 // Field demo/Local.INSTANCE:Ldemo/Local;"
    path = (["ldc #5 // int 524288",
             "invokestatic #6 // Method io/heapy/reflekt/index/ClassAnnotationLookupKt.prepareClassQuery:",
             field] if direct else
            ["invokestatic #8 // Method io/heapy/reflekt/runtime/ClassOperationsKt.indexedClassValue:",
             "checkcast #2 // class demo/Local"])
    code = ["ldc #2 // class demo/Local",
            "invokestatic #3 // Method kotlin/jvm/internal/Reflection.getOrCreateKotlinClass:",
            "getstatic #4 // Field io/heapy/reflekt/model/ClassOperation.OBJECT_INSTANCE:",
            *path, field, "if_acmpne 200"]
    return "\nboolean staticReflection();\n" + "\n".join(f"{i}: {op}" for i, op in enumerate(code)) + "\n\n"


class PassTest(unittest.TestCase):
    def consumer_fixture(self, project):
        classes = project / "app/build/classes/kotlin/main/demo"
        classes.mkdir(parents=True)
        (classes / "ReflektIndex_fixture.class").write_bytes(b"provider")
        (project / "no-all.txt").write_text(
            "class perf.LiteralsKt indexedClassFlag: indexedClassValue: class demo.FastPathKt "
            "ReflektKt.constructorFor: ClassOperation.CREATE_INSTANCE: " + object_fixture(False) +
            "KClass.isInstance: indexedSafeCast: class cases.DirectConstructionKt ClassOperation.CREATE_INSTANCE:")
        (project / "no-all-lite.bytecode").write_text(lite_fixture(False, False))
        (project / "oracle.txt").write_text("case value\n")
        observed = []
        for suffix, full in (("", "false"), ("-full", "true")):
            controls = (f"case value\ncontext dispatch target{suffix}\ncontext-access private\n"
                        "checked-grant hidden [true, false]\nchecked-grant secret isolated\n"
                        "direct-alias sample\ndirect-revoked sample\nenum entries sample\n"
                        "typed-denied ctor IllegalAccessException\nsuspend masks sample\nrevoked defaults sample\n"
                        "F16 absent.map false enter;=null\nF17 load.map false enter;init;=Text(text=generic7)\n"
                        "projected-vararg String[]\nprojected-storage sample\nprojected-nested sample\n"
                        "static-accessor reader sample\nprivate dynamic sample\njava unindexed sample\n"
                        f"external type annotations [{int(full == 'true')}, 0, 1]\n")
            (project / f"probe{suffix}.log").write_text(f"Probe runtime full={full} disabled=none\n" + controls)
            observed.append(f"Probe runtime full={full} disabled={','.join(sorted(PASSES))}\n" + controls)
        (project / "no-all.log").write_text("".join(observed))

    def test_disabled_pass_checks_every_probe_row_on_each_runtime_classpath(self):
        with tempfile.TemporaryDirectory() as work, patch(
                "sys.argv", ["benchmark_passes.py", "--verify-consumer", work, "all"]):
            project = Path(work)
            self.consumer_fixture(project)
            main()
            target = project / "no-all.log"
            original = target.read_text()
            rows = original.splitlines(keepends=True)
            for i, row in enumerate(rows):
                target.write_text("".join(rows[:i] + rows[i + 1:]))
                with self.subTest(index=i, missing=row), self.assertRaisesRegex(ValueError, target.name):
                    main()
                if row.startswith("typed-denied "):
                    changed = row.replace("IllegalAccessException", "IllegalStateException")
                    target.write_text("".join(rows[:i] + [changed] + rows[i + 1:]))
                    with self.subTest(index=i, denied=changed), self.assertRaisesRegex(ValueError, "typed-denied"):
                        main()
                if row.startswith(("F16 ", "F17 ", "projected-vararg ", "external type ")):
                    for changed in (row.strip() + " wrong\n", row * 2):
                        target.write_text("".join(rows[:i] + [changed] + rows[i + 1:]))
                        with self.subTest(index=i, changed=changed), self.assertRaisesRegex(ValueError, target.name):
                            main()
                if row.startswith("checked-grant hidden "):
                    for changed in (row.replace("true, false", "true, true"), row * 2):
                        target.write_text("".join(rows[:i] + [changed] + rows[i + 1:]))
                        with self.subTest(index=i, changed=changed), self.assertRaisesRegex(ValueError, "checked-grant"):
                            main()
            for mutation in (original.replace("full=true", "full=false"),
                             original.replace(",".join(sorted(PASSES)), "none", 1)):
                target.write_text(mutation)
                with self.subTest(mutation=mutation), self.assertRaisesRegex(ValueError, "both probe classpaths"):
                    main()

    def test_enabled_probe_cannot_be_substituted_by_a_disabled_or_wrong_classpath_run(self):
        with tempfile.TemporaryDirectory() as work, patch(
                "sys.argv", ["benchmark_passes.py", "--verify-consumer", work, "all"]):
            project = Path(work)
            self.consumer_fixture(project)
            for name, other in (("probe.log", "probe-full.log"), ("probe-full.log", "probe.log")):
                path = project / name
                original = path.read_text()
                marker, rows = original.split("\n", 1)
                wrong = (project / other).read_text().splitlines()[0]
                for bad in ("", (marker + "\n") * 2, marker.replace("none", next(iter(PASSES))) + "\n", wrong + "\n"):
                    path.write_text(bad + rows)
                    with self.subTest(control=name, bad=bad), self.assertRaisesRegex(ValueError, name):
                        main()
                path.write_text(original)

    def test_lite_literal_and_member_lookup_can_change_independently(self):
        for disabled in (CONTROL, *PASSES, "all"):
            folded = disabled not in ("all", "CONSTANT_FOLDING")
            fused = disabled not in ("all", "MEMBER_LOOKUP_FUSION")
            verify_lite(disabled, lite_fixture(folded, fused))
            for mutant in (lite_fixture(not folded, fused), lite_fixture(folded, not fused)):
                with self.subTest(disabled=disabled), self.assertRaisesRegex(ValueError, "Lite"):
                    verify_lite(disabled, mutant)

    def test_other_lite_methods_cannot_supply_missing_literal_operations(self):
        slow = lite_fixture(False, False)
        for token in ("liteClass:", "KClass.isData:", "class lite/Item"):
            unrelated = slow.replace(token, "").replace("void main();", f"void main();\n    {token}")
            with self.subTest(token=token), self.assertRaisesRegex(ValueError, "Lite"):
                verify_lite("all", unrelated)
        verify_lite("all", slow.replace("void main();", "void main();\n  0: iconst_1"))
        with self.assertRaisesRegex(ValueError, "Lite"):
            verify_lite("all", slow.replace("KClass.getMembers:", "other:"))

    def test_correct_full_output_does_not_mask_an_ignored_lite_flag(self):
        with tempfile.TemporaryDirectory() as work:
            project = Path(work)
            self.consumer_fixture(project)
            with patch("sys.argv", ["benchmark_passes.py", "--verify-consumer", work, "all"]):
                for folded, fused in ((True, False), (False, True), (False, False)):
                    (project / "no-all-lite.bytecode").write_text(lite_fixture(folded, fused))
                    if folded or fused:
                        with self.subTest(folded=folded, fused=fused), self.assertRaisesRegex(ValueError, "Lite"):
                            main()
                    else:
                        main()

    def test_literal_invocation_is_independent_of_fusion(self):
        source = "class perf.LiteralsKt class demo.FastPathKt "
        direct = source + object_fixture(True) + 'demo/Empty."<init>": class cases.DirectConstructionKt cases/WorkingDefault."<init>":'
        slow = ("indexedSingleMember: indexedSingleConstructor: " + source +
                "ReflektKt.constructorFor: ClassOperation.CREATE_INSTANCE: " + object_fixture(False) +
                "KClass.isInstance: indexedSafeCast: "
                "class cases.DirectConstructionKt ClassOperation.CREATE_INSTANCE:")
        providers = provider_calls("sharedFunctionReference", "addPlain", "addShared", "plainClass", "addAnyMethod")
        verify_code("MEMBER_LOOKUP_FUSION", direct, providers, consumer=True)
        verify_code("DIRECT_INVOCATION", slow, providers, consumer=True)
        for token in ("constructorFor:", "OBJECT_INSTANCE:", "isInstance:", "indexedSafeCast:", "CREATE_INSTANCE:"):
            with self.subTest(token=token), self.assertRaises(ValueError):
                verify_code("DIRECT_INVOCATION", slow.replace(token, ""), providers, consumer=True)
        with self.assertRaisesRegex(ValueError, "WorkingDefault"):
            verify_code("DIRECT_INVOCATION", slow + ' cases/WorkingDefault."<init>":', providers, consumer=True)

    def test_object_token_requires_the_expected_receiver_guard_and_dispatch(self):
        for direct in (True, False):
            source = object_fixture(direct)
            wrong = "prepareClassQuery" if direct else "indexedClassValue"
            for broken in (object_fixture(not direct), source + source,
                           source.replace("staticReflection", "unrelated"),
                           source.replace("class demo/Local", "class demo/Other", 1),
                           source.replace(wrong, "other"),
                           source.replace("demo/Local.INSTANCE", "demo/Other.INSTANCE", 1),
                           source.replace("if_acmpne", "pop")):
                with self.subTest(direct=direct, code=broken), self.assertRaisesRegex(ValueError, "OBJECT_INSTANCE"):
                    verify_object_instance("pass", broken, direct)
        with self.assertRaisesRegex(ValueError, "OBJECT_INSTANCE"):
            verify_object_instance("pass", object_fixture(True).replace("524288", "0"), True)

    def test_compact_class_facts_and_any_methods_must_switch_independently(self):
        text = ("indexedSingleMember: indexedSingleConstructor: indexedMemberTarget: indexedConstructorTarget:"
                " class perf.LiteralsKt")
        for token in (b"plainClass", b"addAnyMethod"):
            with self.subTest(token=token), self.assertRaisesRegex(ValueError, token.decode()):
                verify_code("COMPACT_METADATA", text, provider_calls("sharedFunctionReference", token.decode()))

    def test_shared_provider_must_use_the_exact_index_bridge(self):
        text = ("indexedSingleMember: indexedSingleConstructor: indexedMemberTarget: indexedConstructorTarget:"
                " class perf.LiteralsKt")
        for names in [("sharedFunction",), ("sharedFunctionReferenceOther",),
                      ("sharedFunctionReference", "sharedFunction")]:
            with self.subTest(names=names), self.assertRaisesRegex(ValueError, "sharedFunction"):
                verify_code("COMPACT_METADATA", text, provider_calls(*names))

    def test_control_covers_every_optimization(self):
        definition = Path(__file__).resolve().parents[1] / "compiler/shared/io/heapy/reflekt/Optimization.kt"
        self.assertEqual(set(re.findall(r"^\s+([A-Z_]+),$", definition.read_text(), re.M)), set(PASSES))
        self.assertEqual(set().union(*(operations(p) for p in PASSES)), operations(CONTROL))

    def test_ignoring_the_requested_disable_flag_is_a_failure(self):
        text = ("indexedSingleMember: indexedSingleConstructor: indexedMemberTarget: indexedConstructorTarget:"
                " indexedClassFlag: indexedClassValue: class perf.LiteralsKt")
        providers = provider_calls("sharedFunctionReference", "addPlain", "addShared", "plainClass", "addAnyMethod")
        verify_code(CONTROL, text, providers)
        with self.assertRaisesRegex(ValueError, "UNKNOWN"):
            verify_code("UNKNOWN", text, providers)
        for key in PASSES:
            with self.subTest(key=key):
                with self.assertRaisesRegex(ValueError, key):
                    verify_code(key, text, providers)
        verify_code("CONSTANT_FOLDING", text + " indexedClassFlag:", providers)
        verify_code("QUERY_SPECIALIZATION", text + " indexedClassValue:", providers)
        verify_code("MEMBER_LOOKUP_FUSION", "class perf.LiteralsKt", providers)
        verify_code("DIRECT_INVOCATION", text.replace("Target:", "Other:"), providers)
        verify_code("SHARED_REFERENCES", text, provider_calls("addPlain", "plainClass", "addAnyMethod"))
        verify_code("COMPACT_METADATA", text, provider_calls("sharedFunctionReference"))

    def test_literal_property_does_not_allocate_a_single_element_vararg(self):
        text = ("indexedSingleMember: indexedSingleConstructor: indexedMemberTarget: indexedConstructorTarget:"
                " class perf.LiteralsKt literalProperty(int);"
                " 1: anewarray #11 // class kotlin/reflect/KProperty1")
        with self.assertRaisesRegex(ValueError, "anewarray"):
            verify_code(CONTROL, text, provider_calls("sharedFunctionReference", "addPlain", "addShared", "plainClass", "addAnyMethod"))

    def test_disabling_every_pass_checks_every_transformation(self):
        bytecode = "class perf.LiteralsKt indexedClassFlag: indexedClassValue:"
        verify_code("all", bytecode, b"provider")
        for token in ("indexedClassFlag:", "indexedClassValue:"):
            with self.subTest(token=token), self.assertRaises(ValueError):
                verify_code("all", bytecode.replace(token, ""), b"provider")
        for token in ("sharedFunctionReference", "sharedFunction", "addPlain", "addShared", "plainClass", "addAnyMethod"):
            with self.subTest(token=token), self.assertRaises(ValueError):
                verify_code("all", bytecode, provider_calls(token))
