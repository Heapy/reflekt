import copy
import hashlib
import json
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

from benchmark import check_dependencies
from benchmark_allocations import prepare
from benchmark_inputs import resolved_jars, verified_sizes
from benchmark_pair import ADAPTER_ENGINES, ENGINES, trial_order
from benchmark_scale import build
from benchmark_workload import dependencies, require_same
from compare_budgets import decision, main as compare_budgets, read_run, report, summary


def record(name, data):
    return dict(name=name, bytes=len(data), sha256=hashlib.sha256(data).hexdigest())


class ClasspathTest(unittest.TestCase):
    def setUp(self):
        work = tempfile.TemporaryDirectory()
        self.addCleanup(work.cleanup)
        self.project = Path(work.name)

    def test_raw_evidence_rejects_repeated_fields_and_non_finite_samples(self):
        from benchmark_inputs import raw_json, same
        raw = self.project / "readings.json"
        raw.write_text('{"fork":[{"ns":12.5}]}')
        same(raw_json(raw), {"fork": [{"ns": 12.5}]}, raw)
        for value in ('{"ns":3,"ns":12.5}', 'NaN', 'Infinity', '-Infinity', '1e500'):
            raw.write_text('{"fork":[' + value + ']}')
            with self.subTest(value=value), self.assertRaises(ValueError):
                raw_json(raw)
        for value in (True, 1.0):
            with self.assertRaises(ValueError):
                same({"ns": value}, {"ns": 1}, raw)

    def test_isolated_engines_reject_duplicate_reflection_versions(self):
        jars = {"kotlin-reflect-2.5.0.jar": 3, "kotlin-reflect-2.4.21.jar": 3}
        with self.assertRaises(RuntimeError):
            check_dependencies("full", jars)

    def test_scale_edit_may_change_the_application_but_not_its_dependencies(self):
        app, stdlib = self.project / "scale.jar", self.project / "kotlin-stdlib-2.5.0.jar"
        app.write_bytes(b"first")
        stdlib.write_bytes(b"jar")
        cp = os.pathsep.join(map(str, (app, stdlib)))
        row = {}
        with patch("benchmark_scale.compile_model", return_value=((cp,), {})):
            _, clean = build(self.project, "full", True, None, row, {})
            app.write_bytes(b"other")
            _, edit = build(self.project, "full", False, None, row, {})
            self.assertNotEqual(clean["application"], edit["application"])
            stdlib.write_bytes(b"bar")
            with self.assertRaisesRegex(ValueError, "classpath changed"):
                build(self.project, "full", False, None, row, {})

    def test_handle_classpath_excludes_build_directories_and_rejects_foreign_binaries(self):
        jar = self.project / "reflekt-runtime-1.jar"
        jar.write_bytes(b"v1")
        cp = os.pathsep.join(map(str, (self.project, jar)))
        entries = resolved_jars(cp, application=None)
        self.assertEqual([record(jar.name, b"v1")], entries)
        with self.assertRaisesRegex(ValueError, "published"):
            verified_sizes(entries, {"reflekt-runtime": {"bytes": 2, "sha256": hashlib.sha256(b"v2").hexdigest()}})
        with self.assertRaisesRegex(ValueError, "published"):
            verified_sizes([record("reflekt-compiler-1.jar", b"v1")], {
                "reflekt-compiler": {"bytes": 2, "sha256": hashlib.sha256(b"v1").hexdigest()}})

    def test_same_external_libraries_in_order_across_runtime_layouts(self):
        stdlib = record("kotlin-stdlib-2.5.0.jar", b"stdlib")
        for module in ("kotlin-reflect", "kotlinx.reflect.lite"):
            library = record(module + "-1.jar", b"dependency")

            def identify(runtime, external):
                entries = [record("api-benchmarks.jar", b"program")]
                entries += [record(name + "-1.jar", name.encode()) for name in runtime] + external
                artifact = dict(classpath=entries, jars={item["name"]: item["bytes"] for item in entries})
                published = {name: dict(bytes=len(name), sha256=hashlib.sha256(name.encode()).hexdigest())
                             for name in runtime}
                return dependencies({"kotlin": "2.5.0"}, artifact, dict(classpathProtocol=1, published=published))

            legacy = identify(["runtime"], [library, stdlib])
            split = ["reflekt-runtime", "reflekt-core",
                     "reflekt-lite" if module.startswith("kotlinx") else "reflekt-fallback"]
            require_same({"before": legacy, "after": identify(split, [library, stdlib])})
            changed = record(library["name"], b"dependencx")
            for other in ([changed, stdlib], [stdlib, library]):
                with self.subTest(module=module, other=other), self.assertRaisesRegex(ValueError, "workload"):
                    require_same({"before": legacy, "after": identify(split, other)})

    def scale(self, core_bytes=b"core"):
        stdlib = record("kotlin-stdlib-2.5.0.jar", b"stdlib")
        runtime = record("reflekt-runtime-1.jar", b"v1")
        core = record("reflekt-core-1.jar", core_bytes)

        def engine(indexed, *jars):
            size = dict(providers=500 if indexed else 0, indexCompressedBytes=int(indexed),
                        directories=int(indexed), jarBytes=5, dependencies={jar["name"]: jar["bytes"] for jar in jars})

            def trials(content):
                return [dict(kotlinMs=2 if indexed else 1, wallMs=4, application=record("scale.jar", content))
                        for _ in range(11)]

            return dict(size=size, clean=trials(b"clean"), incremental=trials(b"edit"), runtimeJars=[*jars])

        scale = {"full": engine(False, record("kotlin-reflect-2.5.0.jar", b"full"), stdlib),
                 "reflekt": engine(True, runtime, core, stdlib)}
        manifest = {j["name"].removesuffix("-1.jar"): dict(bytes=j["bytes"], sha256=j["sha256"])
                    for j in (runtime, core)}
        return dict(revision="sample", java="jdk", platform="host", workload={"sha256": "abc", "kotlin": "2.5.0"},
                    published=manifest, daemon=13, warmups=5, results={"500": scale}, classpathProtocol=1)

    @staticmethod
    def selections(folder, data):
        if data.get("buildProtocol") == 3:
            for index, row in enumerate(data.get("series", [])):
                log = folder / data["buildPair"] / str(index) / f"codecache-{row['daemon']}.txt"
                log.parent.mkdir(parents=True, exist_ok=True)
                log.touch()

    def test_paired_replay_rejects_missing_or_saturated_gradle_code_cache(self):
        data = self.timed_builds()
        self.replay(data)
        folder = self.project / "scale" / data["buildPair"]
        log = next((folder / "11").glob("codecache-*.txt"))
        log.write_text("[warning][codecache] CodeCache is full.")
        with self.assertRaisesRegex(ValueError, "CodeCache"):
            read_run(self.project, "sample", "standard", builds_only=True)
        log.unlink()
        with self.assertRaisesRegex(ValueError, "selection"):
            read_run(self.project, "sample", "standard", builds_only=True)

    def replay(self, data):
        path = self.project / "scale/measurements.json"
        path.parent.mkdir(exist_ok=True)
        path.write_text(json.dumps(data))
        self.selections(path.parent, data)
        return read_run(self.project, "sample", "standard", builds_only=True)

    def series(self, *, candidate=False, controls=(1000, 1000, 1000), overheads=(2000, 2000, 2000), core_bytes=b"core"):
        data = self.scale(core_bytes)
        template = data.pop("results")
        del data["daemon"], data["warmups"]
        data.update(profile="standard", buildPair="1" * 32, series=[])
        for i, (control, cost) in enumerate(zip(controls, overheads)):
            results = copy.deepcopy(template)
            pid = (200 if candidate else 100) + i
            results["500"]["reflekt"]["size"]["indexCompressedBytes"] = 1 if candidate else 2
            for name, engine in results["500"].items():
                for phase in ("clean", "incremental"):
                    for trial in engine[phase]:
                        time = control + (cost if name == "reflekt" else 0)
                        trial.update(kotlinMs=time, wallMs=time + 100, daemon=pid)
            data["series"].append(dict(id=i, daemon=pid, warmups=5, results=results))
        return data

    def compare_series(self, before, after):
        return report(self.replay(before), self.replay(after), "standard", builds_only=True)

    def clean_overhead(self, **candidate):
        rows = self.compare_series(self.series(), self.series(candidate=True, **candidate))
        return next(r for r in rows if r["metric"] == "Clean Kotlin overhead")

    def replicated(self, candidate=False):
        data = self.series(candidate=candidate, controls=(1000,) * 12,
                           overheads=tuple(1400 + n if candidate else 2000 for n in range(-6, 6)))
        data["buildProtocol"] = 2
        return data

    def timed_builds(self, candidate=False, *, extra_index=0, extra_wall=0, adapters=False):
        data = self.with_adapters(candidate, 10) if adapters else self.replicated(candidate)
        engines = ADAPTER_ENGINES if adapters else ENGINES
        side = "after" if candidate else "before"
        data["buildProtocol"] = 3
        for series in data["series"]:
            for name, engine in series["results"]["500"].items():
                for phase in ("clean", "incremental"):
                    for trial, sample in enumerate(engine[phase]):
                        order = trial_order(trial + series["id"], engines)
                        pair = (series["id"] * len(engine[phase]) + trial) * len(order) + order.index((side, name))
                        start = 10_000 * (1 + 2 * pair + (phase == "incremental"))
                        compile_end = start + sample["kotlinMs"]
                        tasks = {}
                        if phase == "clean":
                            tasks[":scale:clean"] = [start - 1, start, "executed"]
                        tasks[":scale:compileKotlin"] = [start, compile_end, "executed"]
                        if name.startswith("reflekt"):
                            elapsed = 7 + extra_index
                            tasks[":scale:indexReflekt"] = [compile_end, compile_end + elapsed, "executed"]
                            sample["wallMs"] += elapsed + extra_wall
                            compile_end += elapsed
                        tasks[":scale:jar"] = [compile_end, compile_end + 10, "executed"]
                        tasks[":scale:scaleClasspath"] = [compile_end + 10, compile_end + 15, "executed"]
                        sample["gradle"] = dict(daemon=series["daemon"], engine=name, tasks=tasks)
        return data

    def test_build_replay_requires_clean_then_edit_in_the_interleaved_daemon_order(self):
        for adapters in (False, True):
            before = self.timed_builds(adapters=adapters)
            after = self.timed_builds(True, adapters=adapters)
            self.compare_series(before, after)
            for name, phase, delta in (("full", "incremental", -12_000), ("full", "clean", -20_000),
                                       ("reflekt", "clean", -40_000)):
                changed = copy.deepcopy(after)
                row = changed["series"][0]["results"]["500"][name][phase][0]
                for task in row["gradle"]["tasks"].values():
                    task[0] += delta
                    task[1] += delta
                # Every individual build, PID, median and per-phase sequence remains valid.
                self.replay(changed)
                with self.subTest(adapters=adapters, engine=name, phase=phase), self.assertRaises(ValueError):
                    self.compare_series(before, changed)

    def test_whole_build_exposes_work_outside_kotlin_without_moving_the_kotlin_budget(self):
        def results(**extra):
            return {r["metric"]: r for r in self.compare_series(self.timed_builds(), self.timed_builds(True, **extra))}

        reference = results()
        for change in (dict(extra_index=5000), dict(extra_wall=5000)):
            with self.subTest(change=change):
                rows = results(**change)
                self.assertEqual(reference["Clean Kotlin overhead"], rows["Clean Kotlin overhead"])
                for label in ("Clean", "One-file"):
                    for kind in ("Gradle overhead", "overhead outside compileKotlin", "indexReflekt task"):
                        metric = f"{label} {kind}"
                        actual = rows[metric]
                        delta = 0 if "index" in kind and "extra_wall" in change else 5000
                        self.assertEqual(delta, actual["after"] - reference[metric]["after"])
                        self.assertEqual("monitor", actual["budget"])
                        self.assertEqual([delta + x for x in reference[metric]["daemonChanges"]], actual["daemonChanges"])
                        self.assertEqual(12, len(actual["daemonChanges"]))

    def test_invalid_or_downgraded_gradle_task_evidence_is_inconclusive(self):
        data = self.timed_builds()
        self.replay(data)
        for mutation in ("pid", "engine", "absent", "dropped", "cached", "overlap", "negative",
                         "nonfinite", "phase", "control", "downgrade", "reused"):
            changed = copy.deepcopy(data)
            models = changed["series"][0]["results"]["500"]
            row = models["reflekt"]["clean"][0]
            evidence = row["gradle"]
            tasks = evidence["tasks"]
            index = tasks[":scale:indexReflekt"]
            if mutation == "pid":
                evidence["daemon"] += 1
            elif mutation == "engine":
                evidence["engine"] = "lite"
            elif mutation == "absent":
                del row["gradle"]
            elif mutation == "dropped":
                del tasks[":scale:indexReflekt"]
            elif mutation == "cached":
                index[2] = "up-to-date"
            elif mutation == "overlap":
                index[0] -= 1
            elif mutation == "negative":
                index[1] = -1
            elif mutation == "nonfinite":
                index[1] = float("inf")
            elif mutation == "phase":
                del tasks[":scale:clean"]
            elif mutation == "control":
                models["full"]["clean"][0]["gradle"]["tasks"][":scale:indexReflekt"] = index
            elif mutation == "downgrade":
                changed["buildProtocol"] = 2
            elif mutation == "reused":
                models["reflekt"]["clean"][1]["gradle"] = evidence
            with self.subTest(mutation=mutation), self.assertRaises(ValueError):
                self.replay(changed)

    def test_twelve_daemon_pairs_use_only_twelve_independent_overhead_contrasts(self):
        rows = self.compare_series(self.replicated(), self.replicated(True))
        row = next(r for r in rows if r["metric"] == "Clean Kotlin overhead")
        self.assertEqual(12, row["daemonPairs"])
        self.assertEqual(list(range(-6, 6)), row["margins"])
        self.assertEqual("uncertain", row["verdict"])
        # Eleven degrees of freedom. Within-process trials do not shrink this interval.
        radius = 2.20098516 * (13 / 12) ** .5
        for observed, expected in zip(row["interval"], (-.5 - radius, -.5 + radius), strict=True):
            self.assertAlmostEqual(expected, observed)

    def test_daemon_replication_rejects_truncation_unknown_protocols_and_mixed_replays(self):
        for protocol in (None, False, 2.0, 1, 2, 3):
            with self.subTest(protocol=protocol), self.assertRaises(ValueError):
                self.replay(dict(self.series(), buildProtocol=protocol))
        for count in (0, 1, 2, 3, 4, 11, 13):
            data = self.replicated()
            data["series"] = (data["series"] * 2)[:count]
            with self.subTest(count=count), self.assertRaises(ValueError):
                self.replay(data)
        with self.assertRaisesRegex(ValueError, "protocol"):
            self.compare_series(self.series(), self.replicated(True))
        unsigned = self.replicated()
        del unsigned["buildProtocol"]
        with self.assertRaises(ValueError):
            self.replay(unsigned)

    def test_only_the_daemon_pairs_are_independent_build_observations(self):
        # 33 apparent observations collapse to three independent values, −500, −500 and +100 ms.
        row = self.clean_overhead(overheads=(900, 900, 1500))
        self.assertEqual((2000, 1100), (row["before"], row["after"]))
        self.assertEqual(3, row["daemonPairs"])
        self.assertEqual("uncertain", row["verdict"])
        low, high = row["interval"]
        self.assertAlmostEqual(-300 - 4.3026527299 * 200, low)
        self.assertAlmostEqual(-300 + 4.3026527299 * 200, high)
        self.assertEqual(row["interval"], row["controls"][0]["adjustedInterval"])

    def test_edit_observations_carry_paired_uncertainty_without_changing_acceptance(self):
        before, after = self.series(), self.series(candidate=True, overheads=(1000, 1000, 1000))
        for run, delta in zip(after["series"], (33, 1, 44)):
            for trial in run["results"]["500"]["reflekt"]["incremental"]:
                trial["kotlinMs"] = 3000 + delta
                trial["wallMs"] = 3100 + delta
        rows = self.compare_series(before, after)
        by_name = {r["metric"]: r for r in rows}
        for key in ("One-file Kotlin edit", "One-file build wall time"):
            row = by_name[key]
            self.assertEqual("monitor", row["budget"])
            self.assertIsNone(row["interval"])
            self.assertEqual([33, 1, 44], row["daemonChanges"])
            lo, hi = row["changeInterval"]
            self.assertAlmostEqual(-29.49, lo, places=2)
            self.assertAlmostEqual(81.49, hi, places=2)
        self.assertEqual([0, 0, 0], by_name["full one-file Kotlin edit"]["daemonChanges"])
        outcome = decision(rows, "a", "b", "standard", "builds")
        self.assertTrue(outcome["met"])
        self.assertEqual(2, outcome["checked"])
        self.assertIn("Paired build changes", summary(rows, outcome))

    def test_daemon_contrasts_preserve_pairing_and_exact_boundary(self):
        rows = self.compare_series(self.series(overheads=(90, 300, 2100)),
                                   self.series(candidate=True, overheads=(63, 210, 1470)))
        outcome = decision(rows, "a", "b", "standard", "builds")
        self.assertTrue(outcome["met"])
        row = next(r for r in rows if r["metric"] == "Clean Kotlin overhead")
        self.assertEqual((0, 0), row["interval"])
        self.assertEqual((0, 0), row["controls"][0]["adjustedInterval"])
        self.assertIn("3 independent daemon pairs", summary(rows, outcome))
        self.assertEqual("missed", self.clean_overhead(overheads=(1401,) * 3)["verdict"])

    def test_build_gate_requires_replicated_evidence_and_discards_stale_verdicts(self):
        argv = ["compare_budgets.py", str(self.project), "--builds-only", "--require-met",
                "--before", "sample", "--after", "sample", "--profile", "standard"]
        status = self.project / "budget-status.json"

        def replay(left, right):
            for key, data in (("before", left), ("after", right)):
                folder = self.project / key / "scale"
                folder.mkdir(parents=True, exist_ok=True)
                (folder / "measurements.json").write_text(json.dumps(data))
                self.selections(folder, data)
            with patch("sys.argv", argv):
                compare_budgets()

        left, right = self.series(), self.series(candidate=True, overheads=(1400,) * 3)
        replay(left, right)
        self.assertTrue(json.loads(status.read_text())["met"])
        broken = copy.deepcopy(right)
        del broken["series"][1]["results"]["500"]["full"]["clean"][1]["daemon"]
        with self.assertRaisesRegex(ValueError, "daemon"):
            replay(left, broken)
        self.assertFalse(status.exists())
        for data in (left, right):
            del data["buildPair"]
            data.update(data.pop("series")[0])
        with self.assertRaisesRegex(SystemExit, "Unmet builds"):
            replay(left, right)
        outcome = json.loads(status.read_text())
        self.assertFalse(outcome["met"])
        self.assertEqual({"met": 2}, outcome["counts"])
        self.assertEqual("ineligible", outcome["blockers"][0]["verdict"])
        self.assertIn("Historical builds cannot certify", (self.project / "summary.md").read_text())

    def test_per_pair_drift_and_noise_cannot_certify_clean_overhead(self):
        drift = self.clean_overhead(controls=(810,) * 3, overheads=(1377,) * 3)
        self.assertEqual(("met", "incomparable"), (drift["rawVerdict"], drift["verdict"]))
        self.assertEqual((300, 300), drift["controls"][0]["adjustedInterval"])
        noise = self.clean_overhead(controls=(810, 1000, 1190), overheads=(1377,) * 3)
        self.assertEqual(("met", "uncertain"), (noise["rawVerdict"], noise["verdict"]))
        # A median across daemons would conceal the first bad control.
        bad = self.clean_overhead(controls=(799, 1000, 1000), overheads=(850,) * 3)
        self.assertEqual("incomparable", bad["verdict"])
        limit = self.clean_overhead(controls=(800,) * 3, overheads=(850,) * 3)
        self.assertEqual("met", limit["verdict"])

    def test_build_replay_requires_complete_matching_independent_series(self):
        def reassign(series, pid):
            series["daemon"] = pid
            for engine in series["results"]["500"].values():
                for phase in ("clean", "incremental"):
                    for sample in engine[phase]:
                        sample["daemon"] = pid

        def change_app(engine):
            for trial in engine["clean"]:
                trial["application"]["sha256"] = "2" * 64

        changes = {
            "different run": lambda d, s, r: d.update(buildPair="2" * 32),
            "missing identity": lambda d, s, r: d.pop("buildPair"),
            "wrong profile": lambda d, s, r: d.update(profile="smoke"),
            "missing classpath protocol": lambda d, s, r: d.pop("classpathProtocol"),
            "too few pairs": lambda d, s, r: d["series"].pop(),
            "out of order": lambda d, s, r: d["series"].reverse(),
            "missing warmup": lambda d, s, r: s.update(warmups=4),
            "reuse in series": lambda d, s, r: reassign(s, 200),
            "reuse across revisions": lambda d, s, r: reassign(s, 102),
            "restart on edit": lambda d, s, r: r["incremental"][4].update(daemon=300),
            "missing sample": lambda d, s, r: r["clean"].pop(),
            "different output": lambda d, s, r: change_app(r),
            "different control": lambda d, s, r: change_app(s["results"]["500"]["full"]),
            "different index": lambda d, s, r: r["size"].update(indexCompressedBytes=3),
            "legacy payload": lambda d, s, r: d.update(daemon=1, warmups=5, results=s["results"]),
        }
        for label, change in changes.items():
            trial = self.series(candidate=True)
            entry = trial["series"][1]
            change(trial, entry, entry["results"]["500"]["reflekt"])
            with self.subTest(label=label), self.assertRaises(ValueError):
                self.compare_series(self.series(), trial)
        with self.assertRaisesRegex(ValueError, "mix"):
            self.compare_series(self.series(), self.scale())
        with self.assertRaisesRegex(ValueError, "positive"):
            self.compare_series(self.series(overheads=(2000, 0, 2000)), self.series(candidate=True))

    def test_saved_scale_reports_cannot_drop_hashes_or_invent_a_published_runtime(self):
        data = self.scale()
        scale = data["results"]["500"]
        runtime = scale["reflekt"]["runtimeJars"][0]
        checked = self.replay(data)
        runtime["sha256"] = hashlib.sha256(b"v2").hexdigest()
        with self.assertRaisesRegex(ValueError, "published"):
            self.replay(data)
        for row in scale.values():
            del row["runtimeJars"]
        with self.assertRaisesRegex(ValueError, "protocol"):
            self.replay(data)
        del data["classpathProtocol"]
        del data["daemon"], data["warmups"]
        archived = self.replay(data)
        report(archived, archived, "standard", builds_only=True)
        with self.assertRaisesRegex(ValueError, "workload"):
            report(archived, checked, "standard", builds_only=True)

    def test_saved_build_evidence_is_required_for_every_paired_trial(self):
        original = self.scale()
        self.replay(original)
        changes = {
            "zero index": lambda d, f, r: r["size"].update(indexCompressedBytes=0),
            "inflated index": lambda d, f, r: r["size"].update(indexCompressedBytes=8),
            "indexed control": lambda d, f, r: f["size"].update(providers=500),
            "empty directory": lambda d, f, r: r["size"].update(directories=0),
            "zero compilation": lambda d, f, r: r["clean"][3].update(kotlinMs=0),
            "nonfinite compilation": lambda d, f, r: f["clean"][0].update(kotlinMs=float("nan")),
            "short wall": lambda d, f, r: r["incremental"][-1].update(wallMs=1),
            "missing app": lambda d, f, r: r["clean"][1].pop("application"),
            "jar drift": lambda d, f, r: r["clean"][1]["application"].update(sha256="2"*64),
            "wrong size": lambda d, f, r: r["size"].update(jarBytes=42),
            "missing edit": lambda d, f, r: r.update(incremental=r["clean"]),
            "warmups": lambda d, f, r: d.update(warmups=0),
            "missing daemon": lambda d, f, r: d.pop("daemon"),
            "core omitted": lambda d, f, r: r["size"]["dependencies"].pop(r["runtimeJars"].pop(1)["name"]),
        }
        for label, change in changes.items():
            trial = copy.deepcopy(original)
            scale = trial["results"]["500"]
            change(trial, scale["full"], scale["reflekt"])
            with self.subTest(label=label), self.assertRaises(ValueError):
                self.replay(trial)

    def test_paired_builds_require_an_unchanged_control(self):
        data = self.scale()
        before = self.replay(data)
        data["daemon"] += 1
        for trial in data["results"]["500"]["full"]["clean"]:
            trial["application"]["sha256"] = "2" * 64
        with self.assertRaisesRegex(ValueError, "workload"):
            report(before, self.replay(data), "standard", builds_only=True)

    def test_allocation_probe_rejects_replaced_repeated_and_reordered_jars(self):
        # Never launch a benchmark. Only dependency verification runs for real.
        folder = self.project / "api-benchmarks/build/full"
        folder.mkdir(parents=True)
        (folder / "full.bytecode.txt").write_text("same code")
        app, full, stdlib = [folder / name for name in
                             ("api-benchmarks.jar", "kotlin-reflect-2.5.0.jar", "kotlin-stdlib-2.5.0.jar")]
        for path in (app, full, stdlib):
            path.write_bytes(b"abc")
        expected = [record(f.name, f.read_bytes()) for f in (app, full, stdlib)]
        report = {"classpathProtocol": 1, "published": {}, "workload": {"kotlin": "2.5.0"}, "artifacts": {
            "full": {"jars": {f["name"]: f["bytes"] for f in expected}, "classpath": expected}}}

        def verify(*deps):
            cp = os.pathsep.join(map(str, (app, *deps)))
            (folder / "classpath.txt").write_text(cp)
            with patch("benchmark_allocations.gradle"), patch("subprocess.check_output", return_value="same code"), \
                    patch("subprocess.run"):
                prepare(self.project, "api", "full", folder, report)

        app.write_bytes(b"probe added")
        verify(full, stdlib)
        with self.subTest("duplicate"), self.assertRaises(ValueError):
            verify(full, stdlib, full)
        with self.subTest("order"), self.assertRaises(ValueError):
            verify(stdlib, full)
        full.write_bytes(b"abd")
        with self.subTest("byte"), self.assertRaises(ValueError):
            verify(full, stdlib)

    def with_adapters(self, candidate=False, count=3):
        data = self.series(candidate=candidate, controls=(1000,) * count, overheads=(1000 if candidate else 2000,) * count)
        data["adapterBuilds"] = True
        modules = {name: record(name + "-1.jar", name.encode()) for name in ("reflekt-fallback", "reflekt-lite")}
        for name, jar in modules.items():
            data["published"][name] = dict(bytes=jar["bytes"], sha256=jar["sha256"])
        for entry in data["series"]:
            models = entry["results"]["500"]
            kotlin = models["full"]["runtimeJars"]
            lite = [record("kotlinx.reflect.lite-1.2.0-RC.jar", b"lite"), kotlin[-1]]
            own = models["reflekt"]["runtimeJars"][:-1]
            for name, model, jars, base, extra in (
                    ("lite", "full", lite, 500, 0),
                    ("reflektLite", "reflekt", [*own, modules["reflekt-lite"], *lite], 500, 2400),
                    ("reflektFull", "reflekt", [*own, modules["reflekt-fallback"], *kotlin], 1000, 1800)):
                value = models[name] = copy.deepcopy(models[model])
                value["runtimeJars"] = jars
                value["size"]["dependencies"] = {j["name"]: j["bytes"] for j in jars}
                for phase in ("clean", "incremental"):
                    for sample in value[phase]:
                        ms = base + (extra // 2 if candidate else extra)
                        sample.update(kotlinMs=ms, wallMs=ms + 200)
        return data

    def test_ten_adapter_daemon_pairs_form_a_complete_rotation(self):
        before, after = [dict(self.with_adapters(side, 10), buildProtocol=2) for side in (False, True)]
        rows = [r for r in self.compare_series(before, after) if "daemonPairs" in r]
        self.assertEqual([10, 10, 10], [r["daemonPairs"] for r in rows])
        with self.assertRaises(ValueError):
            self.replay(dict(self.with_adapters(count=12), buildProtocol=2))
        with self.assertRaises(ValueError):
            self.replay(dict(self.series(controls=(900,) * 10, overheads=(1000,) * 10), buildProtocol=2))

    def test_runtime_size_is_advisory_but_index_size_still_blocks(self):
        before = self.series()
        after = self.series(candidate=True, overheads=(1000,) * 3, core_bytes=b"x" * 204800)
        rows = self.compare_series(before, after)
        result = decision(rows, "a", "b", "standard", "builds")
        self.assertTrue(result["met"])
        self.assertIn("above the advisory 200 KiB", summary(rows, result))
        for entry in after["series"]:
            entry["results"]["500"]["reflekt"]["size"]["indexCompressedBytes"] = 2
        failed = decision(self.compare_series(before, after), "a", "b", "standard", "builds")
        self.assertEqual(["Compressed full index"], [r["metric"] for r in failed["blockers"]])

    def test_build_report_measures_application_and_third_party_jars_separately(self):
        rows = {r["metric"]: r for r in self.compare_series(self.series(), self.series(candidate=True))}
        self.assertEqual(5 / 1024, rows["full application JAR"]["before"])
        self.assertEqual(10 / 1024, rows["full external JARs"]["before"])
        self.assertEqual(6 / 1024, rows["reflekt external JARs"]["before"])
        self.assertEqual(6 / 1024, rows["Minimal runtime"]["before"])
        for row in rows.values():
            if row["budget"] == "monitor":
                self.assertEqual("observed", row["verdict"], row["metric"])

    def test_each_adapter_uses_its_own_control_and_keeps_external_libraries_separate(self):
        before, after = self.with_adapters(), self.with_adapters(True)
        rows = {r["metric"]: r for r in self.compare_series(before, after)}
        self.assertEqual(5 / 1024, rows["lite application JAR"]["before"])
        self.assertEqual(10 / 1024, rows["reflektFull external JARs"]["after"])
        self.assertEqual((6 + len("reflekt-fallback")) / 1024, rows["reflektFull runtime"]["after"])
        for name, control, amount in (("reflektLite", "Lite", 2400), ("reflektFull", "Full", 1800)):
            cost = rows[f"{name} clean Kotlin overhead"]
            self.assertEqual((amount, amount // 2), (cost["before"], cost["after"]))
            self.assertEqual("met", cost["verdict"])
            self.assertEqual(f"{control} clean control", cost["controls"][0]["metric"])
            self.assertEqual(1 / 1024, rows[f"{name} compressed index"]["after"])
            self.assertEqual("observed", rows[f"{name} one-file Kotlin edit"]["verdict"])
        for entry in after["series"]:
            for item in entry["results"]["500"]["reflektLite"]["clean"]:
                item.update(kotlinMs=2700, wallMs=2800)
        outcome = decision(self.compare_series(before, after), "a", "b", "standard", "adapters")
        self.assertFalse(outcome["met"])
        self.assertEqual(["reflektLite clean Kotlin overhead"], [r["metric"] for r in outcome["blockers"]])

    def test_command_distinguishes_adapter_evidence_from_minimal_builds(self):
        def replay(option, left, right):
            for side, data in (("before", left), ("after", right)):
                folder = self.project / side / "scale"
                folder.mkdir(parents=True, exist_ok=True)
                (folder / "measurements.json").write_text(json.dumps(data))
                self.selections(folder, data)
            with patch("sys.argv", ["compare_budgets.py", str(self.project), option, "--require-met",
                                    "--before", "sample", "--after", "sample", "--profile", "standard"]):
                compare_budgets()

        left, right = self.with_adapters(), self.with_adapters(True)
        status = self.project / "budget-status.json"
        replay("--adapter-builds", left, right)
        self.assertEqual("adapters", json.loads(status.read_text())["scope"])
        summary = (self.project / "summary.md").read_text()
        self.assertEqual(1, summary.count("independent daemon pairs"))
        self.assertIn("Only build controls are shown.", summary)
        self.assertNotIn("Historical independent forks", summary)
        self.assertNotIn("Warm intervals", summary)
        self.assertNotIn("Fresh starts", summary)
        with self.assertRaisesRegex(ValueError, "scope"):
            replay("--builds-only", left, right)
        self.assertFalse(status.exists())
        for sides in ((self.series(), right), (left, self.series(candidate=True)), (self.series(), self.series(candidate=True))):
            with self.assertRaisesRegex(ValueError, "scope"):
                replay("--adapter-builds", *sides)
            self.assertFalse(status.exists())

    def test_adapter_inventory_is_exact_and_verifies_both_unmodified_controls(self):
        for name in ("lite", "full", "reflektLite", "reflektFull"):
            for defect in ("missing", "foreign", "bad_digest"):
                with self.subTest(name=name, defect=defect), self.assertRaises(ValueError):
                    report_data = self.with_adapters()
                    row = report_data["series"][1]["results"]["500"]
                    if defect == "missing":
                        del row[name]
                    elif defect == "foreign":
                        row[name] = row["reflekt"]
                    else:
                        row[name]["runtimeJars"][0]["sha256"] = "0" * 64
                    self.replay(report_data)
        for name in ("lite", "full"):
            after = self.with_adapters(True)
            for entry in after["series"]:
                for sample in entry["results"]["500"][name]["clean"]:
                    sample["application"]["sha256"] = "a" * 64
            with self.subTest(name=name), self.assertRaises(ValueError):
                self.compare_series(self.with_adapters(), after)
        unknown = self.with_adapters()
        unknown.pop("adapterBuilds")
        with self.assertRaises(ValueError):
            self.replay(unknown)
        missing = self.series()
        missing["adapterBuilds"] = True
        with self.assertRaises(ValueError):
            self.replay(missing)
