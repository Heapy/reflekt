import unittest
from pathlib import Path
import re

from benchmark_passes import CONTROL, PASSES, operations, verify_code


class PassTest(unittest.TestCase):
    def test_control_covers_every_optimization(self):
        definition = Path(__file__).resolve().parents[1] / "compiler/shared/io/heapy/reflekt/Optimization.kt"
        self.assertEqual(set(re.findall(r"^\s+([A-Z_]+),$", definition.read_text(), re.M)), set(PASSES))
        self.assertEqual(set().union(*(operations(p) for p in PASSES)), operations(CONTROL))

    def test_ignoring_the_requested_disable_flag_is_a_failure(self):
        text = ("indexedSingleMember: indexedSingleConstructor: indexedMemberTarget: indexedConstructorTarget:"
                " indexedClassFlag: indexedClassValue: class perf.LiteralsKt")
        providers = b"sharedFunction addPlain addShared"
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
        verify_code("SHARED_REFERENCES", text, b"addPlain")
        verify_code("COMPACT_METADATA", text, b"sharedFunction")

    def test_literal_property_does_not_allocate_a_single_element_vararg(self):
        text = ("indexedSingleMember: indexedSingleConstructor: indexedMemberTarget: indexedConstructorTarget:"
                " class perf.LiteralsKt literalProperty(int);"
                " 1: anewarray #11 // class kotlin/reflect/KProperty1")
        with self.assertRaisesRegex(ValueError, "anewarray"):
            verify_code(CONTROL, text, b"sharedFunction addPlain addShared")

    def test_disabling_every_pass_checks_every_transformation(self):
        bytecode = "class perf.LiteralsKt indexedClassFlag: indexedClassValue:"
        verify_code("all", bytecode, b"provider")
        for token in ("indexedClassFlag:", "indexedClassValue:"):
            with self.subTest(token=token), self.assertRaises(ValueError):
                verify_code("all", bytecode.replace(token, ""), b"provider")
        for token in (b"sharedFunction", b"addPlain", b"addShared"):
            with self.subTest(token=token), self.assertRaises(ValueError):
                verify_code("all", bytecode, token)
