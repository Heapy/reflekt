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
