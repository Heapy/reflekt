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
