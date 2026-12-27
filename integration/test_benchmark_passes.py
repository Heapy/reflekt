import unittest
from pathlib import Path
import re

from benchmark_passes import CONTROL, PASSES, operations, verify_code


class PassTest(unittest.TestCase):
    def test_literal_invocation_is_independent_of_fusion(self):
        source = "class perf.LiteralsKt class demo.FastPathKt "
        direct = source + 'demo/Empty."<init>": class cases.DirectConstructionKt cases/WorkingDefault."<init>":'
        slow = ("indexedSingleMember: indexedSingleConstructor: " + source +
                "ReflektKt.constructorFor: ClassOperation.CREATE_INSTANCE: ClassOperation.OBJECT_INSTANCE: "
                "KClass.isInstance: indexedSafeCast: "
                "class cases.DirectConstructionKt ClassOperation.CREATE_INSTANCE:")
        providers = b"sharedFunction addPlain addShared plainClass addAnyMethod"
        verify_code("MEMBER_LOOKUP_FUSION", direct, providers, consumer=True)
        verify_code("DIRECT_INVOCATION", slow, providers, consumer=True)
        for token in ("constructorFor:", "OBJECT_INSTANCE:", "isInstance:", "indexedSafeCast:", "CREATE_INSTANCE:"):
            with self.subTest(token=token), self.assertRaises(ValueError):
                verify_code("DIRECT_INVOCATION", slow.replace(token, ""), providers, consumer=True)
        with self.assertRaisesRegex(ValueError, "WorkingDefault"):
            verify_code("DIRECT_INVOCATION", slow + ' cases/WorkingDefault."<init>":', providers, consumer=True)

    def test_compact_class_facts_and_any_methods_must_switch_independently(self):
        text = ("indexedSingleMember: indexedSingleConstructor: indexedMemberTarget: indexedConstructorTarget:"
                " class perf.LiteralsKt")
        for token in (b"plainClass", b"addAnyMethod"):
            with self.subTest(token=token), self.assertRaisesRegex(ValueError, token.decode()):
                verify_code("COMPACT_METADATA", text, b"sharedFunction " + token)

    def test_control_covers_every_optimization(self):
        definition = Path(__file__).resolve().parents[1] / "compiler/shared/io/heapy/reflekt/Optimization.kt"
        self.assertEqual(set(re.findall(r"^\s+([A-Z_]+),$", definition.read_text(), re.M)), set(PASSES))
        self.assertEqual(set().union(*(operations(p) for p in PASSES)), operations(CONTROL))

    def test_ignoring_the_requested_disable_flag_is_a_failure(self):
        text = ("indexedSingleMember: indexedSingleConstructor: indexedMemberTarget: indexedConstructorTarget:"
                " indexedClassFlag: indexedClassValue: class perf.LiteralsKt")
        providers = b"sharedFunction addPlain addShared plainClass addAnyMethod"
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
        verify_code("SHARED_REFERENCES", text, b"addPlain plainClass addAnyMethod")
        verify_code("COMPACT_METADATA", text, b"sharedFunction")

    def test_literal_property_does_not_allocate_a_single_element_vararg(self):
        text = ("indexedSingleMember: indexedSingleConstructor: indexedMemberTarget: indexedConstructorTarget:"
                " class perf.LiteralsKt literalProperty(int);"
                " 1: anewarray #11 // class kotlin/reflect/KProperty1")
        with self.assertRaisesRegex(ValueError, "anewarray"):
            verify_code(CONTROL, text, b"sharedFunction addPlain addShared plainClass addAnyMethod")

    def test_disabling_every_pass_checks_every_transformation(self):
        bytecode = "class perf.LiteralsKt indexedClassFlag: indexedClassValue:"
        verify_code("all", bytecode, b"provider")
        for token in ("indexedClassFlag:", "indexedClassValue:"):
            with self.subTest(token=token), self.assertRaises(ValueError):
                verify_code("all", bytecode.replace(token, ""), b"provider")
        for token in (b"sharedFunction", b"addPlain", b"addShared", b"plainClass", b"addAnyMethod"):
            with self.subTest(token=token), self.assertRaises(ValueError):
                verify_code("all", bytecode, token)
