"""The offline verifier must reject stale or unpaired HotSpot evidence."""
from pathlib import Path
import tempfile
import unittest
from zipfile import ZipFile

from benchmark_inputs import LEGACY, MODULES, fingerprint, resolved_jars
from benchmark_runtime_pair import OPERATIONS, ORIGINAL
from jit_evidence import ENGINES, command
from jit_pair import CASES, archive_classpath, check_input, check_runs, classpath, summary, verify_report


HEAD = "a" * 40
PAIR = "b" * 32


def metadata(side):
    legacy = side == "before"
    names = LEGACY if legacy else ["reflekt-" + key for key in MODULES]
    return dict(revision=ORIGINAL if legacy else HEAD, dirty=False, classpathProtocol=1, side=side,
                pair=PAIR, published={k: dict(sha256="0" * 64, bytes=123) for k in names}, jars={}, paths={})


class PairTest(unittest.TestCase):
    def test_replay_does_not_regenerate_a_partial_jit_report(self):
        import jit_pair
        with tempfile.TemporaryDirectory() as work:
            folder = Path(work)
            for name in ("before", "after"):
                (folder / name).mkdir()
            (folder / "summary.md").write_text("unverified")
            with self.assertRaisesRegex(ValueError, "incomplete JIT"):
                jit_pair.verify(folder, HEAD)
            self.assertFalse((folder / "diagnostics.json").exists())
            self.assertEqual("unverified", (folder / "summary.md").read_text())

    def test_requires_two_specific_clean_revisions_and_complete_publications(self):
        for side in ("before", "after"):
            data = metadata(side)
            check_input(data, side, HEAD)
            for key, value in [("dirty", True), ("dirty", 0), ("revision", "d" * 40), ("classpathProtocol", True),
                               ("classpathProtocol", 0), ("published", {}), ("published", metadata("before" if side == "after" else "after")["published"])]:
                with self.subTest(key=key, side=side), self.assertRaises(ValueError):
                    check_input({**data, key: value}, side, HEAD)
            data["published"][next(iter(data["published"]))]["sha256"] = ""
            with self.assertRaises(ValueError):
                check_input(data, side, HEAD)

    def test_same_vm_process_order_and_all_16_cells(self):
        rows = [dict(side=side, engine=e, classes=n, process=dict(pid=21 + i, jdk=dict(release="17.0.13"),
                     startMillis=i * 10, endMillis=i * 10 + 5))
                for i, (side, e, n) in enumerate((side, e, n) for side in ("before", "after") for e, n in CASES)]
        self.assertEqual(16, len(rows))
        check_runs(rows)
        for changes in (dict(pid=21), dict(jdk=dict(release="17.0.14")), dict(startMillis=4), dict(endMillis=9)):
            with self.subTest(changes=changes), self.assertRaises(ValueError):
                check_runs([rows[0], {**rows[1], "process": {**rows[1]["process"], **changes}}, *rows[2:]])
        for bad in (rows[1:], rows + rows[-1:], rows[::-1], [rows[0], rows[0], *rows[2:]]):
            with self.assertRaises(ValueError):
                check_runs(bad)

    def test_recorded_arguments_bind_each_jvm_to_one_side_and_disable_attach(self):
        for side in ("before", "after"):
            data = metadata(side)
            flags, main = command("reflektLite", 32, data)
            self.assertEqual([f"{PAIR}-{data['revision']}", side, "reflektLite", "invokePair-32-1", "0"], main[1:6])
            self.assertEqual(1, flags.count("-XX:+DisableAttachMechanism"))
            self.assertEqual(1, flags.count("-XX:TieredStopAtLevel=4"))
            self.assertTrue(flags[-1].endswith("pid:filecount=0"))

    def test_archived_classpaths_need_the_actual_published_bytes_and_the_original_layout(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            for side in ("before", "after"):
                folder = root / side
                data = metadata(side)
                for engine in ENGINES:
                    names = ["runtime"] if side == "before" else ["reflekt-core", "reflekt-runtime"]
                    if engine == "reflektLite":
                        if side == "after":
                            names.append("reflekt-lite")
                        names.append("kotlinx.reflect.lite")
                    names.append("kotlin-stdlib")
                    app = root / "api-benchmarks.jar"
                    with ZipFile(app, "w") as archive:
                        archive.writestr("perf/Receivers.class", "same")
                        for op in {case.partition("-")[0] for case in OPERATIONS["cache"]}:
                            archive.writestr(f"perf/jmh_generated/Receivers_{op}_jmhTest.class", "same")
                    jars = [app]
                    for name in names:
                        file = root / f"{name}-2.5.0.jar"
                        file.write_text(name)
                        jars.append(file)
                        if name in data["published"]:
                            data["published"][name] = fingerprint(file)
                    cp = ":".join(map(str, jars))
                    entries = data["jars"][engine] = resolved_jars(cp)
                    archived = archive_classpath(folder, engine, cp, entries)
                    original = data["paths"][engine] = f"{folder}/caller:{archived}"
                    self.assertTrue(classpath(folder, engine, data, dict(kotlin="2.5.0")))
                    for bad in [original.replace(f"/{side}/", "/wrong/"), original.replace("/caller:", "/alien:")]:
                        data["paths"][engine] = bad
                        with self.assertRaises(ValueError):
                            classpath(folder, engine, data, dict(kotlin="2.5.0"))
                    data["paths"][engine] = original
                    for p in map(Path, archived.split(":")):
                        content = p.read_bytes()
                        p.write_bytes(bytes(len(content)))
                        with self.subTest(jar=p.name), self.assertRaises(ValueError):
                            classpath(folder, engine, data, dict(kotlin="2.5.0"))
                        p.write_bytes(content)

    def test_report_separates_a_failed_inline_from_the_standalone_profile(self):
        rows = []
        for side in ("before", "after"):
            for engine, n in CASES:
                target = "inline" if n == 1 else "virtual"
                rows.append(dict(side=side, engine=engine, classes=n, vm="17.0.13", compileId=8,
                                 target=target, sites=[dict(bci=18)], processPauses={"Young": 1}, bytesPerOp=128,
                                 standalone=dict(compileId=7, target=target, sites=[dict(bci=18)])))
        rejected = next(r for r in rows if (r["side"], r["engine"], r["classes"]) == ("after", "reflekt", 32))
        rejected.update(sites=[], target=None, pairRefusal=dict(bci=31, reason="already compiled into a big method",
                                                               calleeCompileId=7, samples=5119))
        text = summary(dict(rows=rows, before=ORIGINAL, after=HEAD))
        cells = [line for line in text.splitlines() if line.startswith(("| before |", "| after |"))]
        self.assertEqual(len(cells), 16)
        refused, = [line for line in cells if "already compiled into a big method" in line]
        self.assertIn("31", refused)
        self.assertIn("| unavailable | virtual 18 |", refused)
        self.assertIn("| inline 18 | inline 18 |", text)
        self.assertNotIn("None", text)

    def test_saved_verdict_is_derived_from_raw_inputs(self):
        with tempfile.TemporaryDirectory() as tmp:
            target = Path(tmp) / "summary.md"
            verify_report(target, "only diagnostics\n", False)
            verify_report(target, "only diagnostics\n", True)
            target.write_text("budget met\n")
            with self.assertRaises(ValueError):
                verify_report(target, "only diagnostics\n", True)
            self.assertEqual("budget met\n", target.read_text())
