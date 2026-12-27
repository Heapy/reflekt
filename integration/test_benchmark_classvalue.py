import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch
from zipfile import ZipFile

from benchmark_classvalue import INDEX, classvalue_source, verify_strategy, verify_variant
from benchmark_inputs import ROOT


class ClassValueTest(unittest.TestCase):
    def test_variant_preserves_the_unusual_kclass_path(self):
        old = (ROOT / INDEX).read_text()
        variant = classvalue_source(old)
        self.assertEqual(old.count("\n"), variant.count("\n"))
        self.assertIn("?: return lookup.entry(type)", variant)
        self.assertIn("return InstalledClasses.find(source)", variant)
        self.assertNotIn("private val local =", variant)
        self.assertNotIn("source.hashCode()", variant)
        for mutation in ('(128)', '?: return lookup.entry(type)', 'val slot = source.hashCode()', 'return entry'):
            with self.subTest(mutation=mutation), self.assertRaises(ValueError):
                classvalue_source(old.replace(mutation, "missing"))

    def test_variant_changes_only_the_index_implementation(self):
        index = 'io/heapy/reflekt/index/IndexKt.class'
        with tempfile.TemporaryDirectory() as work:
            folder = Path(work)

            def jar(name, entries):
                path = folder / name
                with ZipFile(path, "w") as archive:
                    for part, data in entries.items():
                        archive.writestr(part, data)
                return path

            base = {index: b"old", "helper.class": b"same"}
            after = jar("after.jar", base)
            variant = {**base, index: b"new"}
            verify_variant(after, jar("only-index.jar", variant))
            for bad in (base, {index: b"new"}, {**variant, "extra": b"x"}, {**variant, "helper.class": b"bad"}):
                with self.subTest(bad=bad), self.assertRaises(ValueError):
                    verify_variant(after, jar("bad.jar", bad))

    def test_strategy_swaps_and_unrelated_lookups_are_detected(self):
        prefix = " indexedMemberTarget()\nIndexKt.indexedEntry:\n\n indexedEntry()\nLookup.entry:\n"
        suffix = "\n\nClassCache$Values.get:\nClassCache$Values extends java.lang.ClassValue"
        with tempfile.TemporaryDirectory() as work:
            for local in (True, False):
                middle = "InstalledClasses.find:\n"
                if local:
                    middle = middle * 3 + "AtomicReferenceArray Class.hashCode:"
                code = prefix + middle + suffix
                with patch("benchmark_classvalue.subprocess.check_output", return_value=code):
                    verify_strategy("app", Path(work), local=local)
                    with self.assertRaisesRegex(ValueError, "lookup strategy"):
                        verify_strategy("app", Path(work), local=not local)
                for marker in ("IndexKt.indexedEntry:", "Lookup.entry:", "InstalledClasses.find:", "ClassCache$Values.get:"):
                    with self.subTest(local=local, marker=marker), patch(
                            "benchmark_classvalue.subprocess.check_output", return_value=code.replace(marker, "")):
                        with self.assertRaisesRegex(ValueError, "lookup strategy"):
                            verify_strategy("app", Path(work), local=local)
