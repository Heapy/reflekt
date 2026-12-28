import unittest

from closed_bytecode import check_construction


class ConstructionBytecodeTest(unittest.TestCase):
    def test_check_every_allocation_and_require_the_matching_owner(self):
        target = "demo/ClosedLiteralFailure"
        owner = f"13: ldc_w         #348                // class {target}"
        guard = ("16: invokestatic  #190                // Method io/heapy/reflekt/invocation/"
                 "SharedReferencesKt.prepareConstruction:(Ljava/lang/Class;)V")
        allocate = f"20: new           #348                // class {target}"
        valid = "\n".join((owner, guard, "19: nop", allocate))
        check_construction(valid, target)
        check_construction(valid.replace("ldc_w", "ldc").replace("19: nop\n", ""), target)
        for code in ("", owner, valid.replace(guard, "16: nop"), valid.replace(target, "other/Type", 1),
                     valid + "\n" + allocate, "\n".join((owner, allocate, guard))):
            with self.subTest(code=code), self.assertRaises(ValueError):
                check_construction(code, target)
