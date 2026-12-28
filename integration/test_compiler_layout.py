"""Input derivations are independent of compiler IR and selection decisions."""
from unittest import TestCase

from component_oracles import specification as spec


class Layout(TestCase):
    def test_partition_inputs_hit_both_utf16_and_declaration_boundaries(self):
        src = spec.program("parts").splitlines()
        package = src[0].removeprefix("package ")
        names = [package + "." + line.split()[1] for line in src if line.startswith("class ")]
        self.assertEqual(len(names), 97)
        self.assertGreater(len("\n".join(names[:96]).encode("utf-8")), 21000)
        self.assertEqual(len("\n".join(names[:96]).encode("utf-16-le")) // 2, 21000)
        self.assertEqual(len("\n".join(names[:95] + names[96:]).encode("utf-16-le")) // 2, 21001)
        self.assertEqual(sum(row.startswith("fun ") for row in src), 97)
        self.assertEqual(sum(row.startswith("val ") for row in src), 97)
        self.assertEqual(spec.ANSWERS["parts"]["parts.all"].count("|"), 5)
        self.assertEqual(spec.ANSWERS["parts"]["parts.over"].count("|"), 1)
        self.assertNotIn("|", spec.ANSWERS["parts"]["parts.limit"])

    def test_file_facades_distinguish_partial_and_clean_inputs(self):
        actual = spec.ANSWERS["files"]
        self.assertEqual(actual["files.selected"], "Kept:exported:allowed:false")
        self.assertEqual(actual["files.none"], "none")
        self.assertEqual(actual["files.peer"], "External:::true")
        self.assertEqual(actual["files.multi"], ":combined::false")
        self.assertEqual(actual["files.ordinary"], ":standalone::true")
        self.assertEqual(actual["files.props"], "Settings::enabled:false")
        self.assertEqual(actual["files.accessors"], "")

    def test_nonempty_partition_input_does_not_remove_the_zero_property_case(self):
        names = set(spec.answers("parts", False))
        self.assertIn("parts.over", names)
        self.assertEqual(set(spec.answers("parts", True)), names - {"parts.over"})
        self.assertIn("parts.over", spec.answers("parts", False))
