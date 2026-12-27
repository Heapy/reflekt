import tempfile
import unittest
from pathlib import Path
from zipfile import ZipFile

from failure_injection import SERVICE, descriptor, inject


class FailureInjectionTest(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.source = Path(folder.name) / "original.jar"
        self.copy = Path(folder.name) / "changed.jar"
        self.directory = "io.heapy.reflekt.generated.Directory"
        self.file = "injected/ReflektIndex_" + "a" * 24 + ".class"

    def prepare(self, files):
        with ZipFile(self.source, "w") as jar:
            jar.writestr(SERVICE, self.directory + "\n")
            for name, value in files.items():
                jar.writestr(name, value)

    def test_exact_provider_removal(self):
        self.prepare({self.file: b"injected/Detached", "injected/Detached.class": b"injected/Detached"})
        self.assertEqual(inject(self.source, "partialJar", self.copy), [self.file])
        with ZipFile(self.copy) as altered:
            self.assertEqual(altered.namelist(), [SERVICE, "injected/Detached.class"])
            self.assertEqual(altered.read(SERVICE).decode().splitlines(), [self.directory, "injected.Manual"])
        with ZipFile(self.source) as original:
            self.assertIn(self.file, original.namelist())
            self.assertEqual(original.read(SERVICE).decode().splitlines(), [self.directory])

    def test_invalid_partial_jar_must_fail_before_launch(self):
        for entries in ({}, {self.file: b"injected/Other"},
                        {self.file: b"injected/Detached", self.file.replace("aa", "bb"): b"injected/Detached"}):
            with self.subTest(entries=entries), self.assertRaisesRegex(ValueError, "provider removal"):
                self.prepare(entries)
                inject(self.source, "partialJar", self.copy)

    def test_service_changes_are_observable_in_archive(self):
        self.prepare({self.file: b"injected/Detached"})
        for case, entries in (("normal", [self.directory, "injected.Manual"]),
                              ("duplicate", [self.directory, "injected.Manual"] * 2),
                              ("missingProvider", [self.directory, "injected.Manual", "injected.Absent"]),
                              ("missingService", None)):
            with self.subTest(case=case):
                self.assertEqual(inject(self.source, case, self.copy), [])
                with ZipFile(self.copy) as jar:
                    self.assertIn(self.file, jar.namelist())
                    if entries is None:
                        self.assertNotIn(SERVICE, jar.namelist())
                    else:
                        self.assertEqual(jar.read(SERVICE).decode().splitlines(), entries)
        for initial in ([], ["injected.Manual"], [self.directory, self.directory]):
            with self.subTest(initial=initial), self.assertRaisesRegex(ValueError, "generated directories"):
                descriptor(initial, "normal")
        with self.assertRaisesRegex(ValueError, "Unknown scenario"):
            descriptor([self.directory], "typo")
