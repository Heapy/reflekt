"""Fresh plans, ceiling pilots and the historical trust boundary."""
from contextlib import redirect_stdout
from io import StringIO
from pathlib import Path
import subprocess
import sys
from tempfile import TemporaryDirectory
import unittest

from compiler_mutation.evidence import save
from compiler_mutation.plan import VERSIONS, digest
from compiler_observability import write_map
from compiler_profile_control import load
from compiler_profile_grade import REQUIRED, current
from compiler_profile_routes import route, summarize
from compiler_profile_shards import aggregate, report
from test_compiler_profile_grade import value
from test_compiler_profile_routes import population


class CeilingPilotTest(unittest.TestCase):
    def setUp(self):
        temp = TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.bundle = Path(temp.name) / "control"
        self.out = Path(temp.name) / "results"
        self.plan = population("abcdef")
        self.hits = {
            "selectors": {v: [0, 1, 2, 3] for v in VERSIONS},
            "hidden": {v: [0, 1] for v in VERSIONS},  # Two K2 launches.
            "suite": {v: [0, 2, 4] for v in VERSIONS},
            "enums": {VERSIONS[0]: [2, 5], VERSIONS[1]: [2]},
        }

    def select(self, **kw):
        return route(self.plan, self.hits, {}, list(self.hits), shards=1, **kw)

    def test_selects_all_and_only_affordable_pairs_at_the_boundary(self):
        table = self.select(pilot=3)
        self.assertEqual(self.plan["selected"], [r["id"] for r in table])
        self.assertEqual({r["id"]: sorted(r["planned"]) for r in table}, {
            "a": [], "b": ["hidden", "selectors"], "c": ["enums", "selectors", "suite"],
            "d": ["selectors"], "e": ["suite"], "f": [],
        })
        self.assertTrue(all(r["previous"] is None for r in table))
        self.assertEqual([r["id"] for r in self.select(pilot=2) if r["planned"]], ["d", "e"])
        budget = summarize(table, {})
        self.assertEqual((budget["current"], budget["planned_sites"], budget["planned_pairs"],
                          budget["marked_compilers"]), (6, 4, 7, 16))
        for key in ("historical", "new", "removed"):
            self.assertIsNone(budget[key])

    def test_missing_last_trial_fails_replay_interrupted_last_trial_keeps_an_open_slot(self):
        table = self.select(pilot=3)
        results = {r["id"]: {name: dict(status="survived") for name in r["planned"]} for r in table if r["planned"]}
        last = table[1]["planned"][-1]
        del results["b"][last]
        with self.assertRaises(ValueError):
            aggregate(table, [results], hybrid=True)
        for status, exhausted, ceiling in (("timed_out", 3, 2), ("survived", 4, 1)):
            results["b"][last] = dict(status=status)
            joined = aggregate(table, [results], hybrid=True)
            grade = current(self.plan, table, joined, self.hits, pilot=True)
            self.assertEqual((grade["denominator"], grade["deferred"], grade["uncovered"],
                              grade["exhausted"], grade["possible_with_remaining_inputs"]),
                             (6, 1, 1, exhausted, ceiling))
            self.assertFalse(grade["eligible"])

    def test_preflight_bound_matches_replay_when_every_scheduled_mutation_survives(self):
        for options, remaining in ((dict(pilot=2), 3), (dict(pilot=3), 1), (dict(hybrid=2), 2),
                                   (dict(hybrid=3), 0), (dict(hybrid=3, max_sites=1), 4)):
            with self.subTest(options=options):
                table = self.select(**options)
                budget = summarize(table, {})
                trials = {row["id"]: {name: dict(status="survived") for name in row["planned"]} for row in table}
                grade = current(self.plan, table, trials, self.hits, pilot=True)
                self.assertEqual(grade["possible_with_remaining_inputs"], remaining)
                self.assertEqual(budget["possible_if_all_survive"], remaining)

    def test_invalid_or_combined_selection_rejected(self):
        for cap in (True, 0, -1, 1.25, "1"):
            with self.subTest(cap=cap), self.assertRaises(ValueError):
                self.select(pilot=cap)
        for extra in (dict(per_site=1), dict(max_sites=1), dict(pilot_sites=["b"]), dict(hybrid=1)):
            with self.subTest(other=extra), self.assertRaises(ValueError):
                self.select(pilot=3, **extra)

    def test_fresh_merge_never_passes_a_pilot_even_when_it_accidentally_visits_every_site(self):
        plan = dict(population("ab"), compiler="jar")
        profiles = sorted(REQUIRED)
        hits = {name: {VERSIONS[0]: [0], VERSIONS[1]: [1]} for name in profiles}
        hits["selectors"] = {v: [0, 1] for v in VERSIONS}
        (self.bundle / "controls").mkdir(parents=True)
        self.out.mkdir()
        write_map(self.bundle, plan, hits)
        trials = {key: {"selectors": value()} for key in plan["selected"]}
        for mode, expected in (("pilot", 1), ("hybrid", 0)):
            options = dict(shards=1, max_sites=None, per_site=None, **{mode: 1})
            rows = route(plan, hits, {}, profiles, **options)
            save(self.bundle / "routes.json", rows)
            save(self.bundle / "budget.json", summarize(rows, {}))
            manifest = dict(original=None, profiles=profiles, purpose="current-hybrid", options=options)
            save(self.bundle / "manifest.json", manifest)
            with redirect_stdout(StringIO()):
                result = report(self.out, self.bundle, digest(manifest), plan, rows, {}, trials, gate=True)
            self.assertEqual(result, expected)
            self.assertFalse((self.out / "original").exists())
            summary = load(self.out / "summary.json")
            self.assertIsNone(summary["historical"])
            grade = summary["current_score"]
            self.assertEqual((grade["killed"], grade["passed"]), (2, mode == "hybrid"))
            self.assertEqual(grade["target_met"], mode == "hybrid")

    def test_only_the_mandatory_minimum_controls_a_complete_hybrid_merge(self):
        plan = dict(population("abcde"), compiler="jar")
        profiles = sorted(REQUIRED)
        hits = {name: {VERSIONS[0]: [0], VERSIONS[1]: [1]} for name in profiles}
        hits["selectors"] = {v: list(range(5)) for v in VERSIONS}
        (self.bundle / "controls").mkdir(parents=True)
        self.out.mkdir()
        write_map(self.bundle, plan, hits)
        for targeted in (False, True):
            options = dict(shards=1, max_sites=None, per_site=None, hybrid=1)
            if targeted:
                options["pilot_sites"] = plan["selected"]
            rows = route(plan, hits, {}, profiles, **options)
            save(self.bundle / "routes.json", rows)
            save(self.bundle / "budget.json", summarize(rows, {}))
            manifest = dict(original=None, profiles=profiles, purpose="current-hybrid", options=options)
            save(self.bundle / "manifest.json", manifest)
            for n in (1, 2, 4, 5):
                trials = {key: {"selectors": value() if i < n else dict(status="survived")}
                          for i, key in enumerate(plan["selected"])}
                with redirect_stdout(StringIO()):
                    code = report(self.out, self.bundle, digest(manifest), plan, rows, {}, trials, gate=True)
                self.assertEqual(code, int(targeted or n < 2))
                grade = load(self.out / "summary.json")["current_score"]
                self.assertEqual((grade["minimum"], grade["target"]), (2, 5))
                self.assertEqual(grade["passed"], n >= 2 and not targeted)
                self.assertEqual(grade["target_met"], n == 5 and not targeted)

    def test_impossible_bound_or_blocker_fails_a_diagnostic_pilot_and_keeps_unfinished_sites(self):
        plan = dict(population("abc"), compiler="jar")
        hits = {"selectors": {v: [0, 1, 2] for v in VERSIONS}, "hidden": {v: [2] for v in VERSIONS}}
        options = dict(shards=1, max_sites=None, per_site=None, pilot=1)
        rows = route(plan, hits, {}, list(hits), **options)
        (self.bundle / "controls").mkdir(parents=True)
        self.out.mkdir()
        write_map(self.bundle, plan, hits)
        save(self.bundle / "routes.json", rows)
        save(self.bundle / "budget.json", summarize(rows, {}))
        manifest = dict(original=None, profiles=list(hits), purpose="current-hybrid", options=options)
        save(self.bundle / "manifest.json", manifest)
        for first, observation, result, minimum, target, ceiling in (
            (dict(status="survived"), dict(status="survived"), 1, "unreachable", "unreachable", 1),
            (value(), dict(status="survived"), 0, "inconclusive", "unreachable", 2),
            (value(), dict(status="timed_out"), 1, "inconclusive", "inconclusive", 3),
            (value(), value(), 0, "inconclusive", "inconclusive", 3),
        ):
            with self.subTest(first=first, observation=observation):
                trials = dict(a={"selectors": first}, b={"selectors": observation}, c={})
                with redirect_stdout(StringIO()):
                    code = report(self.out, self.bundle, digest(manifest), plan, rows, {}, trials)
                self.assertEqual(code, result)
                summary = load(self.out / "summary.json")
                self.assertEqual((summary["paired_sites"], summary["minimum"], summary["target"]), (3, 2, 3))
                states = {"survived": "exhausted", "timed_out": "blocked", "value_change": "credited"}
                self.assertEqual([entry["availability"] for entry in load(self.out / "profile-results.json")],
                                 [states[first["status"]], states[observation["status"]], "deferred"])
                self.assertEqual(summary["ceiling_pilot"], dict(max_marked_per_version=1, minimum_verdict=minimum,
                                                                target_verdict=target))
                grade = summary["current_score"]
                self.assertEqual((grade["possible_with_remaining_inputs"], grade["deferred"]), (ceiling, 1))
                self.assertFalse(grade["passed"])
                self.assertFalse(grade["target_met"])
        for root in (self.bundle, self.out):
            (root / "original").mkdir()
            with self.assertRaisesRegex(ValueError, "Unexpected historical"):
                report(self.out, self.bundle, digest(manifest), plan, rows, {}, trials)
            (root / "original").rmdir()

    def test_cli_requires_explicit_fresh_or_a_fully_pinned_source_before_building(self):
        launcher = Path(__file__).with_name("compiler_profile_shards.py")
        base = [sys.executable, "-B", launcher, "--bundle", self.bundle, "pack", "--profiles", "selectors",
                "--shards", "1", "--jar", "not-built.jar"]
        pins = ["--plan-id", "--results-sha", "--summary-sha"]
        for args in ([], ["--fresh", "--source", "old"],
                     *[["--fresh", "--pilot", "2", option, "1"]
                       for option in ("--max-sites", "--pilot-sites", "--hybrid", "--per-site")],
                     *[["--fresh", pin, "unexpected"] for pin in pins],
                     *[["--source", "absent", *[s for p in pins if p != pin for s in (p, "old")]] for pin in pins]):
            result = subprocess.run([*base, *args], capture_output=True, text=True)
            with self.subTest(args=args):
                self.assertEqual(result.returncode, 2, result.stderr)
                self.assertNotIn("Traceback", result.stderr)
        self.assertFalse(self.bundle.exists())


if __name__ == "__main__":
    unittest.main()
