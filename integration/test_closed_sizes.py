import struct
import tempfile
import unittest
from pathlib import Path
from zipfile import BadZipFile, ZipFile, ZIP_DEFLATED

from closed_sizes import dex_files, input_files


def dex(methods=6, classes=2):
    data = bytearray(112 + 8 * methods + 32 * classes)
    data[:8] = b"dex\n038\0"
    struct.pack_into("<III", data, 32, len(data), 112, 0x12345678)
    struct.pack_into("<IIII", data, 88, methods, 112, classes, 112 + methods * 8)
    return bytes(data)


class ClosedSizesTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.archive = Path(temp.name) / "app.zip"

    def write(self, files):
        with ZipFile(self.archive, "w", ZIP_DEFLATED) as out:
            for name, data in files.items():
                out.writestr(name, data)

    def test_counts_every_dex_including_secondary_files(self):
        self.write({"classes2.dex": dex(7, 3), "classes.dex": dex(), "META-INF/info": b"not code"})
        summary = dex_files(self.archive)
        self.assertEqual(len(dex()) + len(dex(7, 3)), summary["bytes"])
        self.assertEqual(13, summary["methodIds"])
        self.assertEqual(5, summary["classDefs"])
        self.assertEqual(["classes.dex", "classes2.dex"], [item["name"] for item in summary["files"]])
        self.assertLess(summary["compressedBytes"], summary["bytes"])

    def test_non_contiguous_dex_or_corrupt_header_fails_the_measurement(self):
        invalid = (
            {}, {"classes2.dex": dex()}, {"classes.dex": dex(), "classes3.dex": dex()},
            {"classes.dex": dex(), "ignored.dex": dex()}, {"classes.dex": b"dex\n038\0"},
            {"classes.dex": dex()[:-1]}, {"classes.dex": b"C" + dex()[1:]},
            {"classes.dex": dex()[:88] + b"\xff" * 4 + dex()[92:]},
        )
        for files in invalid:
            with self.subTest(files=list(files)):
                self.write(files)
                with self.assertRaises(ValueError):
                    dex_files(self.archive)
        self.archive.write_bytes(b"corrupt")
        with self.assertRaises(BadZipFile):
            dex_files(self.archive)

    def test_input_identity_includes_bytes_and_rejects_an_ambiguous_classpath(self):
        self.archive.write_bytes(b"one")
        first = input_files([self.archive])
        self.assertEqual(3, first[0]["bytes"])
        self.archive.write_bytes(b"two")
        self.assertNotEqual(first, input_files([self.archive]))
        with self.assertRaises(ValueError):
            input_files([self.archive, self.archive])
