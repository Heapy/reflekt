"""A successful run of Counter alone cannot establish a compiler option's effect."""
import unittest

from . import examples


class OptionTest(unittest.TestCase):
    def test_report_belongs_to_the_report_sample_only(self):
        row = ("i: Reflekt compilation report: calls=2 constants=0 direct=0 standard=0 "
               "indexed=2 fallback=0 unsupported=0 supportedCoverage=100.0%\n")
        header = "> Task :report:compileKotlin\n"
        other = "> Task :combined:compileKotlin\n" + row
        examples.verify_report(other + header + row)
        for text in (header + other, other + header, other + header + row * 2,
                     header + row.replace("calls=2", "calls=0")):
            with self.subTest(log=text), self.assertRaisesRegex(AssertionError, "report"):
                examples.verify_report(text)

    def test_each_transform_has_a_distinct_control(self):
        fused = "io/heapy/reflekt/runtime/ClassOperationsKt.indexedSingleMember"
        unfused = "io/heapy/reflekt/runtime/ClassOperationsKt.indexedClassValue"
        original = "kotlin/reflect/KClass.getMembers"
        check = "kotlin/reflect/KClass.isInstance"
        invoke = "io/heapy/reflekt/resolution/CallableResolverKt.indexedCallable"
        direct = "  15: instanceof #4 // class Counter\n"

        def code(*methods, literal=False):
            calls = "".join(f"   7: invokeinterface #9, 2 // InterfaceMethod {m}:()V\n" for m in methods)
            return calls + (direct if literal else "")

        enabled = code(fused, invoke, literal=True)
        disabled = code(original, check)
        unoptimized = code(unfused, check, invoke)
        for name, valid, mutants in (
            ("minimal", enabled, (disabled, unoptimized, code(fused, invoke))),
            ("disabled", disabled, (enabled, unoptimized, disabled + code(invoke))),
            ("unoptimized", unoptimized, (enabled, disabled, code(fused, check, invoke),
                                           code(unfused, invoke, literal=True), unoptimized + code(fused))),
        ):
            examples.verify_rewrites(name, valid)
            for value in mutants:
                with self.subTest(name=name, code=value), self.assertRaisesRegex(AssertionError, name):
                    examples.verify_rewrites(name, value)
