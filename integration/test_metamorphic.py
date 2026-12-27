from collections import Counter
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest import TestCase

from fuzz.build import KOTLIN, prepare, variants
from fuzz.observations import compare, expected, operations
from metamorphic import EVENTS, THROWS, sources, verify

SHARED = {"call", "constructor", "optional", "modifiers", "lookup", "construct", "throws.receiver", "throws.argument"}
FULL = {"bound", "bound-property", "bound-suspend", "members", "hash", "property",
        "anchors", "reflexive", "transitive", "opposite", "bound-write", "throws.bound-receiver",
        "throws.bound-argument"}


def sample(name, events=None):
    if events is None:
        events = EVENTS.get(name, "")
    counts = Counter(events.split(",")) if events else {}
    calls = ",".join(f"{key}={value}" for key, value in counts.items())
    cause = THROWS.get(name, "")
    return "\t".join(["observe", "p0", name, "-" if cause else "true", cause, calls, events])


class MetamorphicTest(TestCase):
    def setUp(self):
        temp = TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        sources(self.root / "fixture")

    def test_independent_probe_modules_and_full_law_inventory(self):
        prepare(self.root, list(variants()), reference=False)
        self.assertNotIn("oracle", (self.root / "settings.gradle.kts").read_text())
        for surface, names in [("Full", SHARED | FULL), ("Lite", SHARED)]:
            file = self.root / "fixture" / f"{surface}0.kt"
            keys = operations(file)
            self.assertCountEqual([("p0", name) for name in names], keys)
            values = "\n".join(sample(name) for _, name in keys)
            self.assertFalse(verify(expected(file.parent, KOTLIN[-1], surface.lower(), values, throws=THROWS)))

    def test_rejects_each_false_law_even_if_all_passes_agree(self):
        for name in SHARED | FULL:
            if not name.startswith("throws."):
                with self.subTest(name=name):
                    row = sample(name).replace("\ttrue\t", "\tfalse\t")
                    self.assertTrue(verify([row]))

    def test_throws_before_later_arguments_and_traces_match_across_optimizers(self):
        for name, changes in {
            "throws.receiver": ["type,receiver,unexpected", "type,receiver,receiver"],
            "throws.argument": ["type,argument,receiver", "type,argument"],
            "throws.bound-receiver": ["receiver,unexpected", "receiver,receiver"],
            "throws.bound-argument": ["argument,receiver", "argument"],
            "lookup": ["type,argument,receiver,body", "type,receiver,argument,body,body"],
        }.items():
            for events in changes:
                with self.subTest(name=name, events=events):
                    row = sample(name, events)
                    self.assertTrue(verify([row]))
                    self.assertTrue(compare([sample(name)], row))
