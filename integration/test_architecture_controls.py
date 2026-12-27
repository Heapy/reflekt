import unittest

from architecture_controls import verify


class ArchitectureControlsTest(unittest.TestCase):
    command = 'integration/optimizations.sh "$version" all FIRST SECOND'
    controls = {"FIRST": ("one",), "SECOND": ("two",)}

    def test_requires_an_executable_control_for_each_option(self):
        verify(set(self.controls), self.controls, self.command)
        for mutant in ("all", "FIRST FIRST", "FIRST # SECOND", "FIRST SECOND OTHER"):
            with self.subTest(mutant), self.assertRaisesRegex(ValueError, "integration"):
                verify(set(self.controls), self.controls, self.command.replace("FIRST SECOND", mutant))

    def test_rejects_an_empty_benchmark_or_new_option(self):
        with self.assertRaisesRegex(ValueError, "performance"):
            verify(set(self.controls), dict(self.controls, FIRST=()), self.command)
        with self.assertRaisesRegex(ValueError, "performance"):
            verify(set(self.controls) | {"OTHER"}, self.controls, self.command)

    def test_isolation_controls_use_the_published_pass_order(self):
        from optimization_matrix import PASSES, variants
        matrix = variants()
        self.assertEqual(list(PASSES), matrix["enabled"])
        self.assertEqual([], matrix["disabled"])
        self.assertEqual(2 + len(PASSES), len(matrix))
        for omitted in PASSES:
            self.assertEqual([name for name in PASSES if name != omitted], matrix["without_" + omitted])
        matrix["enabled"].clear()
        self.assertEqual(list(PASSES), variants()["enabled"])
