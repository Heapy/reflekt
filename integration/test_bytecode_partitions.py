"""Preserve boundaries when the compiler changes how it groups callable rows."""
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

from bytecode_partitions import PARTITIONS, validate, write_sources
from classfiles import Report


def partitions():
    rows = []
    for group, middle, parts in PARTITIONS:
        for size, count in zip(range(middle - 1, middle + 2), parts):
            base = f"limits/{group}{size}/ReflektIndex_"
            nested = group in ("rows", "inline", "cost", "payload")
            for number in range(1 if nested else count):
                rows.append(("CLASS", base + str(number), "49", "512"))
            if nested:
                name = "payloadPart" if group == "payload" else "members"
                for index in range(count):
                    rows.append(("METHOD", base + "0", f"register${name}{index}", "()V", "17", "200"))
    return rows


class PartitionChecks(unittest.TestCase):
    def test_member_limits_include_any_and_use_the_exact_annotation_argument_count(self):
        with TemporaryDirectory() as folder:
            sources = write_sources(Path(folder)) / "src/main/kotlin"
            for total in (47, 48, 49):
                rows = (sources / f"rows{total}.kt").read_text()
                self.assertEqual(total, rows.count("val p") + 3)
            for total in (1023, 1024, 1025):
                for group in ("cost", "inline"):
                    text = (sources / f"{group}{total}.kt").read_text()
                    args = text.split("@limits.Marker(")[-1].partition(")")[0]
                    self.assertEqual(list(range(total - 13)), list(map(int, args.split(", "))))
                    self.assertEqual(text.count("@limits.Marker("), 2 if group == "cost" else 1)

    def test_require_exact_helper_ordinals_in_the_owning_provider(self):
        rows = partitions()
        validate(Report(tuple(rows)))
        for package in ("rows49", "cost1025", "inline1025", "payload1025"):
            index = next(i for i, row in enumerate(rows)
                         if row[0] == "METHOD" and f"/{package}/" in row[1] and row[2].endswith("1"))
            kind, owner, name, *tail = rows[index]
            for bad in (name[:-1] + "2", name[:-1] + "0", "register$properties1", name + "$0"):
                with self.subTest(package=package, bad=bad), self.assertRaisesRegex(ValueError, package):
                    validate(Report(tuple(rows[:index] + [(kind, owner, bad, *tail)] + rows[index + 1:])))
            with self.assertRaisesRegex(ValueError, package):
                changed = (kind, owner + "$Nested", name, *tail)
                validate(Report(tuple(rows[:index] + [changed] + rows[index + 1:])))
