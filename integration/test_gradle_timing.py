"""The recorded task sequence must belong to this daemon, engine and clean/edit invocation."""
from pathlib import Path
import tempfile
import unittest

import gradle_timing


class GradleTimingTest(unittest.TestCase):
    def setUp(self):
        work = tempfile.TemporaryDirectory()
        self.addCleanup(work.cleanup)
        self.root = Path(work.name)
        self.log = self.root / "scale-tasks.tsv"

    def test_listener_uses_fresh_data_and_preserves_a_zero_duration_up_to_date_index(self):
        gradle_timing.install(self.root)
        self.log.write_text("stale")
        command = []
        output = gradle_timing.attach(command, self.root)
        self.assertIn("--init-script", command)
        self.assertEqual(self.log, output)
        self.assertFalse(output.exists())
        with self.assertRaises(FileNotFoundError):
            gradle_timing.read(output)
        text = """1394\treflekt
:scale:compileKotlin\t1000\t1100\texecuted
:scale:indexReflekt\t1100\t1100\tup-to-date
:scale:jar\t1100\t1103\texecuted
:scale:scaleClasspath\t1104\t1106\texecuted
"""
        self.log.write_text(text)
        sample = dict(wallMs=220, kotlinMs=100, daemon=1394, gradle=gradle_timing.read(self.log))
        gradle_timing.validate(sample, "reflekt", False)
        self.assertEqual(0, gradle_timing.duration(sample, "indexReflekt"))
        self.assertEqual(120, gradle_timing.outside(sample))
        for bad in (text + text.splitlines()[1], text.replace("1000", "nan"), text.replace("1394", "")):
            with self.subTest(text=bad), self.assertRaises(ValueError):
                self.log.write_text(bad)
                gradle_timing.read(self.log)
        with self.assertRaisesRegex(ValueError, "Kotlin report"):
            gradle_timing.validate(dict(sample, kotlinMs=99), "reflekt", False)
        for wall in (101, 0, float("inf"), False):
            with self.subTest(wall=wall), self.assertRaises(ValueError):
                gradle_timing.validate(dict(sample, wallMs=wall), "reflekt", False)
