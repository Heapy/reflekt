from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch

import benchmark_allocations as allocations
from benchmark_allocations import check_inputs, parse_batches, compare, probe


class AllocationTest(unittest.TestCase):
    def test_jmh_must_match_the_rebuilt_consumer(self):
        baseline = dict(revision="first", dirty=False)
        candidate = dict(revision="second", dirty=False, published={"runtime": "sha"})
        # Older JMH reports lack a dirty flag and a published manifest.
        original = dict(revision="first", java="jdk", suite="api", profile="smoke", platform="host")
        updated = dict(original, **candidate)
        check_inputs(original, baseline, "api", "smoke", "jdk", "host")
        check_inputs(updated, candidate, "api", "smoke", "jdk", "host")
        for field in ("revision", "published", "dirty", "java", "platform", "suite", "profile"):
            with self.subTest(field=field), self.assertRaisesRegex(ValueError, "JMH"):
                check_inputs({**updated, field: "changed"}, candidate, "api", "smoke", "jdk", "host")
        with self.assertRaisesRegex(ValueError, "dirty"):
            check_inputs(dict(updated, profile="standard", dirty=True), dict(candidate, dirty=True),
                         "api", "standard", "jdk", "host")

    def test_exact_controls_and_complete_batches(self):
        trial = parse_batches("4096 0 327680 128 256 384", 2)
        self.assertEqual(0, trial["zeroBytes"])
        self.assertEqual([256, 384], trial["bytes"])
        with self.assertRaisesRegex(ValueError, "zero"):
            parse_batches("4096 1 327680 128 256 384", 2)
        with self.assertRaisesRegex(ValueError, "positive"):
            parse_batches("4096 0 128 128 256 384", 2)
        with self.assertRaisesRegex(ValueError, "incomplete"):
            parse_batches("4096 0 327680 128 256", 2)
        with self.assertRaisesRegex(ValueError, "incomplete"):
            parse_batches("4096 0 327680 128 256 -1", 2)

    def test_truncated_controls_do_not_certify_an_allocation_trial(self):
        with self.assertRaisesRegex(ValueError, "control count"):
            parse_batches("1 0 80 128 0 0", 2)

    def test_diagnostics_are_isolated_and_preserve_both_engines_and_revisions(self):
        with tempfile.TemporaryDirectory() as folder:
            output = Path(folder)
            driver = output / "fixture.py"
            # Any logging flag in a measured process breaks the machine-readable output.
            driver.write_text("""
import sys
args = sys.argv[1:]
if args[0].startswith("-Xlog:"):
    log, cp, revision, collector, main, action, count, warmups, batches, tag = args
    assert collector == "perf.AllocationTargets"
    assert 'jit+inlining=debug' in log and 'jit+compilation=debug' in log and 'gc=info' in log
    with open(log.split(":file=")[1].split(":pid,")[0], "w") as stream:
        print(revision, main, action, file=stream)
    print(tag)
else:
    cp, revision, main, action, count, warmups, batches = args
    print(4096, 0, 327680, count, *([1] * int(batches)))
""")
            with patch.object(allocations, "JAVA", [sys.executable, "-S", str(driver)]):
                paths, revisions = {}, {"before": "old", "after": "new"}
                for side, version in revisions.items():
                    jar = output / side / "api-benchmarks.jar"
                    jar.parent.mkdir()
                    jar.write_text(version)
                    paths[side] = str(jar)
                inputs = {k: allocations.resolved_jars(v) for k, v in paths.items()}
                report = dict(revisions={k: {"revision": v} for k, v in revisions.items()},
                              classpaths={s: {e: inputs for e in ("reflekt", "reflektLite")}
                                          for s in ("api", "dispatch")})
                for suite, action in (("api", "invokeDefault"), ("dispatch", "findAndInvoke"),
                                      ("api", "read"), ("dispatch", "invoke")):
                    for engine in ("reflekt", "reflektLite"):
                        results = probe(paths, suite, engine, action, "standard", output, report)
                        for side, revision in paths.items():
                            self.assertEqual(len(results[side]), 3)
                            self.assertTrue(all(f["bytes"] == [1] * 6 for f in results[side]))
                            log = output / f"{side}-{suite}-{engine}-{action}.inlining.log"
                            self.assertTrue(log.is_file(), log)
                            tag = log.with_name(log.name.replace(".inlining.log", ".targets")).read_text().strip()
                            self.assertTrue(tag.startswith(f"{side}-{suite}-{engine}-{action}-{revisions[side]}-"))
                            self.assertEqual(log.read_text().strip(),
                                             f"{revision} {allocations.DRIVERS[suite]} {action}")
                probe(paths, "api", "full", "read", "standard", output, report)
                probe(paths, "api", "reflekt", "findAndInvoke", "smoke", output, report)
                with self.assertRaisesRegex(ValueError, "driver"):
                    allocations.capture(output, report, "before", "api", "reflekt", "read",
                                        ["-cp", paths["before"], "perf.AllocationProbe", "invoke", "262144", "8", "6"])
                with self.assertRaisesRegex(ValueError, "classpath"):
                    allocations.capture(output, report, "before", "api", "reflekt", "read",
                                        ["-cp", paths["after"], "perf.AllocationProbe", "read", "262144", "8", "6"])
            self.assertEqual(16, len(list(output.glob("*.log"))))

    def test_forks_are_independent_and_fractional_changes_remain_visible(self):
        def trials(extra):
            return [parse_batches(f"4096 0 327680 65536 0 {extra}", 2) for _ in range(3)]
        row = compare(trials(0), trials(1), "standard")
        self.assertEqual(1 / (65536 * 2), row["after"])
        self.assertEqual("missed", row["verdict"])
        self.assertEqual("met", compare(trials(0), trials(0), "standard")["verdict"])
        self.assertEqual("preview", compare(trials(0)[:1], trials(1)[:1], "smoke")["verdict"])
        with self.assertRaisesRegex(ValueError, "fork"):
            compare(trials(0), trials(1)[:1], "standard")
