import unittest
from metadata_profile import histogram, observed, schedule, widths, compare


class ProfileTest(unittest.TestCase):
    def test_histogram_requires_complete_totals_and_keeps_engine_live_bytes_separate(self):
        rows = ("   1:  12  640  [B (java.base@17)\n"
                "   2:  2   128  io.heapy.reflekt.index.TypeEntry\n"
                "   3:  1    64  kotlin.reflect.jvm.internal.KClassImpl\n"
                "Total   15    832\n")
        self.assertEqual(histogram(rows), {
            "heap": 832, "instances": 15, "reflekt": 128, "full": 64, "lite": 0, "entries": 2})
        for invalid in ("", rows[:-11], rows.replace("640", "639"), rows + rows):
            with self.assertRaises(ValueError):
                histogram(invalid)

    def test_forks_and_observers_cannot_be_interchanged(self):
        text = "OPENED 2\nLOAD 30\nFIRST [100, 8]\nREPEAT [7, 6]\n"
        self.assertEqual([100, 8], observed(text, 2, 2, False)["first"])
        for bad in (text.replace("OPENED 2", "OPENED 3"), text.replace("7, 6", "6"),
                    text.replace("100", "-1"), text + text, "BEFORE\n" + text):
            with self.assertRaises(ValueError):
                observed(bad, 2, 2, False)
        with self.assertRaises(ValueError):
            observed(text, 2, 2, True)
        with self.assertRaises(ValueError):
            observed(text.replace("OPENED 2", "OPENED true"), 2, 1, False)
        with self.assertRaises(ValueError):
            observed(text.replace("[7, 6]", "null"), 2, 2, False)

    def test_orders_balance_the_first_revision_and_each_pair_is_contiguous(self):
        first = schedule(0)
        second = schedule(1)
        self.assertNotEqual(first, second)
        self.assertEqual(set(first), set(second))
        for order, leader in ((first, "before"), (second, "after")):
            for left, right in zip(order[::2], order[1::2]):
                self.assertEqual(left[0], right[0])
                self.assertEqual(leader, left[1])
                self.assertNotEqual(left[1], right[1])

    def test_histograms_and_file_observer_agree_on_touched_classes(self):
        baseline = "   1:  12  640  [B\nTotal 12 640\n"
        used = "   1:   2   96  io.heapy.reflekt.index.TypeEntry\nTotal 2 96\n"
        timings = "OPENED 2\nLOAD 30\nFIRST [100, 8]\nREPEAT [7, 6]\n"
        left = "POOLS metaspace=3200 classSpace=800\n"
        right = "POOLS metaspace=5400 classSpace=900\n"
        raw = "BEFORE\n" + left + baseline + "AFTER\n" + right + used + timings
        result = observed(raw, 2, 2, True)
        self.assertEqual(-544, result["liveBytes"])
        self.assertEqual((3200, 800), (result["before"]["metaspace"], result["before"]["classSpace"]))
        self.assertEqual((5400, 900), (result["after"]["metaspace"], result["after"]["classSpace"]))
        for bad in (raw.replace(used, baseline), raw.replace(left, ""), raw.replace(right, ""),
                    raw.replace(right, right * 2), raw.replace(left, "").replace(right, left + right),
                    raw.replace("800", "4100"), raw.replace("3200", "-1"), raw.replace("900", "0"),
                    raw.replace("classSpace", "heap"), raw + right):
            with self.subTest(bad=bad), self.assertRaises(ValueError):
                observed(bad, 2, 2, True)
        with self.assertRaises(ValueError):
            observed(left + timings, 2, 2, False)
        legacy = raw.replace(left, "").replace(right, "")
        with self.assertRaises(ValueError):
            observed(legacy, 2, 2, True)
        self.assertEqual(-544, observed(legacy, 2, 2, True, heap_only=True)["liveBytes"])
        with self.assertRaises(ValueError):
            observed(raw, 2, 2, True, heap_only=True)

    def test_each_histogram_including_observer_warmup_forced_a_full_collection(self):
        from metadata_profile import gc_pauses
        line = "[0.211s][info][gc] GC(0) Pause Full (Heap Inspection Initiated GC) 1M->1M(256M) 4.806ms\n"
        self.assertEqual([4.806] * 3, gc_pauses(line * 3, True))
        self.assertEqual([], gc_pauses("[0.1s][info][gc] Using G1\n", False))
        for log, memory in (("", False), ("truncated", False), (line, False), (line * 2, True),
                            (line.replace("4.806ms", "missing") * 3, True)):
            with self.assertRaises(ValueError):
                gc_pauses(log, memory)

    def test_changed_observation_jar_cannot_be_attributed_to_the_measured_revision(self):
        import tempfile
        from pathlib import Path
        from metadata_profile import verify_classpath
        from benchmark_inputs import resolved_jars
        with tempfile.TemporaryDirectory() as folder:
            jar = Path(folder) / "scale.jar"
            jar.write_bytes(b"fixture")
            row = dict(runtimeJars=[], setupBuild=dict(application=resolved_jars(str(jar), jar.name)[0]))
            verify_classpath(str(jar), row)
            jar.write_bytes(b"mutated")
            with self.assertRaises(ValueError):
                verify_classpath(str(jar), row)

    def test_variants_keep_the_same_number_of_methods_across_cardinalities(self):
        self.assertEqual(0, widths(1).count("fun extra"))
        self.assertEqual(63, widths(64).count("fun extra"))
        with self.assertRaises(ValueError):
            widths(0)

    def test_reports_a_paired_interval_only_on_independent_rounds(self):
        self.assertEqual((None, 2, 4), compare([2], [4]))
        self.assertEqual(((2, 2), 5, 7), compare([3, 5, 7], [5, 7, 9]))
        with self.assertRaises(ValueError):
            compare([3, 4], [3])


class ProfileReplayTest(unittest.TestCase):
    def archive(self, root, heap_only):
        import gzip
        import json
        from metadata_profile import API, report
        directory = root / "3x2"
        directory.mkdir(exist_ok=True)
        revisions = {side: dict(revision=side, dirty=False) for side in ("before", "after")}
        build = dict(compilation=dict(files=["Sample.kt"]), kotlinMs=1)
        shape = dict(classes=3, width=2, artifacts={}, trials={})
        for engine in API:
            shape["artifacts"][engine] = {
                side: dict(setupBuild=build, editBuild=build, size=dict(providers=3)) for side in revisions}
            for touched in (1, 3):
                sides = shape["trials"].setdefault(str(touched), {})[engine] = {}
                count = touched if engine.startswith("reflekt") else 0
                values = [10] * touched
                timings = f"OPENED {count}\nLOAD 1\nFIRST {values}\nREPEAT {values}\n"
                for side in revisions:
                    sides[side] = {}
                    for mode in ("latency", "memory"):
                        memory = mode == "memory"
                        pool = "" if heap_only else "POOLS metaspace=3200 classSpace=800\n"
                        body = f"BEFORE\n{pool} 1: 1 32 [B\nTotal 1 32\nAFTER\n{pool} 1: 1 32 [B\n"
                        if count:
                            body += f" 2: {count} {count * 16} io.heapy.reflekt.index.TypeEntry\n"
                        body += f"Total {1 + count} {32 + count * 16}\n"
                        text = (body if memory else "") + timings
                        raw = directory / f"{engine}-{touched}-{side}-{mode}-0"
                        with gzip.open(raw.with_suffix(".txt.gz"), "wt") as stream:
                            stream.write(text)
                        gc = "Pause Full (Heap Inspection Initiated GC) 1M->1M(256M) 1.0ms\n" * 3
                        raw.with_suffix(".gc").write_text(gc if memory else "[gc] Using G1\n")
                        item = observed(text, touched, count, memory, heap_only=heap_only)
                        sides[side][mode] = [dict(item, processNs=1, pausesMs=[1.] * 3 if memory else [])]
        data = dict(profile="smoke", revisions=revisions, cases=[shape])
        (root / "measurements.json").write_text(json.dumps(data))
        (root / "summary.md").write_text(report(data, heap_only=heap_only))
        return data

    def test_replay_checks_the_binary_and_source_inputs_of_both_engines(self):
        import copy
        import json
        from pathlib import Path
        import shutil
        from tempfile import TemporaryDirectory
        from benchmark_inputs import LEGACY, MODULES, ORIGINAL, ROOT
        from metadata_profile import API, JAVA, PROBE, digest, replay, report, sources
        from replay import gradle_distribution
        from scale_compilation import SAMPLE, source_inventory
        from test_scale_protocol import jars

        head, info = "a" * 40, dict(bytes=1024, sha256="d" * 64)
        with TemporaryDirectory() as work:
            folder = Path(work)
            data = self.archive(folder, False)
            case = data["cases"][0]
            project = folder / "fixture"
            shutil.copytree(ROOT / "integration/scale/src", project / "scale/src")
            shutil.copyfile(ROOT / "integration/settings.gradle.kts", project / "settings.gradle.kts")
            case["workload"] = sources(project, 3, 2)
            data.update(observer=digest(PROBE), java=JAVA, filesystemCache="uncontrolled",
                        host=dict(java='openjdk version "17.0.1"', gradle=gradle_distribution(), python="3.13",
                                  system="Linux", machine="x86_64"))
            for side in ("before", "after"):
                before = side == "before"
                names = LEGACY if before else ["reflekt-" + m for m in MODULES]
                data["revisions"][side].update(revision=ORIGINAL if before else head, classpathProtocol=1,
                                               published={m: info for m in names})
                for engine in API:
                    entries = jars(engine, info, legacy=before)
                    indexed = engine.startswith("reflekt")
                    size = dict(providers=3 if indexed else 0, directories=int(indexed), jarBytes=1024,
                                indexCompressedBytes=200 if indexed else 0,
                                dependencies={j["name"]: j["bytes"] for j in entries})
                    entry = case["artifacts"][engine][side] = dict(size=size, runtimeJars=entries)
                    for key in ("setupBuild", "editBuild"):
                        clean = key == "setupBuild"
                        files = sorted(source_inventory(project, engine)) if clean else [SAMPLE]
                        entry[key] = dict(compilation=dict(files=files, reason="clean" if clean else "edit"),
                                          kotlinMs=1, wallMs=2, application=dict(
                                              name="scale.jar", bytes=1024, sha256=("c" if clean else "e") * 64))

            def verify(raw, revision=head):
                (folder / "measurements.json").write_text(json.dumps(raw))
                (folder / "summary.md").write_text(report(raw))
                return replay(folder, after=revision)

            self.assertEqual(40, verify(data))
            with self.assertRaises(ValueError):
                verify(data, "b" * 40)
            for change in ("jdk", "gradle", "heap", "observer", "dirty", "base", "workload", "runtime",
                           "stale", "control", "clean", "edit", "footprint", "duplicate key"):
                with self.subTest(change=change), self.assertRaises(ValueError):
                    raw = copy.deepcopy(data)
                    shape = raw["cases"][0]
                    item = shape["artifacts"]["reflekt"]["after"]
                    if change == "jdk":
                        raw["host"]["java"] = 'openjdk version "21.0.4"'
                    elif change == "gradle":
                        raw["host"]["gradle"] = "other"
                    elif change == "heap":
                        raw["java"][-2] = "-Xmx128m"
                    elif change == "observer":
                        raw["observer"] = "0" * 64
                    elif change == "dirty":
                        raw["revisions"]["after"]["dirty"] = True
                    elif change == "base":
                        raw["revisions"]["before"]["revision"] = "1" * 40
                    elif change == "workload":
                        shape["workload"]["allSources"] = "6" * 64
                    elif change == "runtime":
                        item["runtimeJars"][1]["sha256"] = "8" * 64
                    elif change == "stale":
                        item["editBuild"]["application"] = item["setupBuild"]["application"]
                    elif change == "control":
                        shape["artifacts"]["lite"]["before"]["editBuild"]["application"]["sha256"] = "1" * 64
                    elif change == "clean":
                        item["setupBuild"]["compilation"]["files"][0] = SAMPLE
                    elif change == "edit":
                        item["editBuild"]["compilation"]["files"] = ["Other.kt"]
                    elif change == "footprint":
                        item["size"]["jarBytes"] += 1
                    else:
                        (folder / "measurements.json").write_text('{"profile":"quick",' + json.dumps(data)[1:])
                        (folder / "summary.md").write_text(report(data))
                        replay(folder, after=head)
                        continue
                    verify(raw)

    def test_replay_checks_every_fork_pool_pause_and_published_summary(self):
        import json
        from pathlib import Path
        from tempfile import TemporaryDirectory
        from metadata_profile import replay
        with TemporaryDirectory() as work:
            folder = Path(work)
            self.archive(folder, True)
            self.assertEqual(40, replay(folder, heap_only=True))
            with self.assertRaises(ValueError):
                replay(folder)
            data = self.archive(folder, False)
            rows = []
            self.assertEqual(40, replay(folder, observations=rows))
            heap, = [r for r in rows if r["engine"] == "reflekt" and r["metric"] == "Engine" and r["touched"] == 3]
            self.assertEqual(dict(classes=3, width=2, engine="reflekt", touched=3, opened=3, metric="Engine",
                                  unit="KiB", before=48/1024, after=48/1024, change95=None), heap)
            self.assertFalse(any(r["metric"] == "Next classes" and r["touched"] == 1 for r in rows))
            with self.assertRaises(ValueError):
                replay(folder, heap_only=True)
            samples = data["cases"][0]["trials"]["3"]["reflekt"]["after"]["memory"]
            for change in (dict(after=dict(samples[0]["after"], metaspace=8192)), dict(pausesMs=[1., 1., 2.])):
                original = samples[0]
                samples[0] = dict(original, **change)
                (folder / "measurements.json").write_text(json.dumps(data))
                with self.assertRaisesRegex(ValueError, "reflekt-3-after-memory-0"):
                    replay(folder)
                samples[0] = original
            samples.append(samples[0])
            (folder / "measurements.json").write_text(json.dumps(data))
            with self.assertRaises(ValueError):
                replay(folder)
            self.archive(folder, False)
            (folder / "3x2/unplanned.gc").touch()
            with self.assertRaisesRegex(ValueError, "Unexpected raw"):
                replay(folder)
            (folder / "3x2/unplanned.gc").unlink()
            (folder / "summary.md").write_text("stale")
            unverified = []
            with self.assertRaisesRegex(ValueError, "summary"):
                replay(folder, observations=unverified)
            self.assertEqual([], unverified)
            self.archive(folder, False)
            (folder / "3x2/reflekt-1-before-memory-0.gc").write_text("[gc] Using G1\n")
            with self.assertRaisesRegex(ValueError, "inspection"):
                replay(folder)


class ProfileCompilationTest(unittest.TestCase):
    def setUp(self):
        import tempfile
        from pathlib import Path
        from test_compiler_memory import API

        work = tempfile.TemporaryDirectory()
        self.addCleanup(work.cleanup)
        self.projects = {side: Path(work.name) / side for side in ("before", "after")}
        self.revisions = {side: dict(published={}, classpathProtocol=1, revision=side, dirty=False)
                          for side in self.projects}
        for project in self.projects.values():
            (project / "scale/src/main/kotlin").mkdir(parents=True)
            (project / API).parent.mkdir(parents=True)
            (project / API).touch()
            (project / "settings.gradle.kts").write_text(
                'kotlin("jvm") version providers.gradleProperty("compiler").getOrElse("2.5.0")\n')

    def prepare(self, *, repeated=False, stale=False):
        import os
        from subprocess import CompletedProcess
        from unittest.mock import patch
        from zipfile import ZipFile
        from metadata_profile import prepare
        from test_compiler_memory import CLEAN, EDIT, SAMPLE

        def invoke(command, **kwargs):
            if ":scale:scaleClasspath" in command:
                project = command[command.index("-p") + 1]
                clean = ":scale:clean" in command
                sample = (project / SAMPLE).read_text()
                self.assertIn("number + delta" if clean else "number - delta", sample)
                self.assertEqual(15, sample.count("fun extra"))
                reports = project / "build/reports/kotlin-build"
                reports.mkdir(parents=True, exist_ok=True)
                files = "\n".join(f"    scale/src/main/kotlin/{name}.kt" for name in ("Extra1", "Survey"))
                report = CLEAN.replace(f"    {SAMPLE}", f"    {SAMPLE}\n{files}") if clean else EDIT
                if repeated and not clean:
                    report = report.replace("    " + SAMPLE, f"    {SAMPLE} <- repeated\n    {SAMPLE}")
                (reports / f"{clean}.txt").write_text(report)
                folder = project / "scale/build/full"
                folder.mkdir(parents=True, exist_ok=True)
                jar = folder / "scale.jar"
                if clean or not stale:
                    with ZipFile(jar, "w") as archive:
                        archive.writestr("perf/Sample.class", sample)
                jars = [folder / f"kotlin-{name}-2.5.0.jar" for name in ("reflect", "stdlib")]
                for dep in jars:
                    dep.touch()
                (folder / "classpath.txt").write_text(os.pathsep.join(map(str, (jar, *jars))))
            return CompletedProcess(command, 0, stdout="")

        with patch("metadata_profile.API", ["full"]), patch("metadata_profile.subprocess.run", side_effect=invoke):
            return prepare(self.projects, self.revisions, 2, 16)

    def test_edit_preserves_width_and_runtime_uses_the_verified_clean_application(self):
        from metadata_profile import report, verify_classpath
        from test_compiler_memory import SAMPLE

        _, rows, commands = self.prepare()
        for side, row in rows["full"].items():
            self.assertEqual(4, len(row["setupBuild"]["compilation"]["files"]))
            self.assertEqual([SAMPLE], row["editBuild"]["compilation"]["files"])
            self.assertEqual("was modified since last time", row["editBuild"]["compilation"]["reason"])
            self.assertIn("number + delta", (self.projects[side] / SAMPLE).read_text())
            self.assertNotEqual(row["setupBuild"]["application"], row["editBuild"]["application"])
            verify_classpath(commands["full", side][0], row)
        live = dict(reflekt=0, full=48, lite=0, metaspace=4096, classSpace=2048)
        end = dict(live, metaspace=8192, classSpace=1024)
        trials = {side: dict(latency=[dict(first=[100, 8], repeat=[7, 6], opened=0)],
                             memory=[dict(before=live, after=end, liveBytes=32, opened=0)])
                  for side in self.projects}
        shape = dict(classes=2, width=16, artifacts=rows, trials={"2": {"full": trials}})
        data = dict(profile="smoke", cases=[shape], revisions=self.revisions)
        text = report(data)
        self.assertIn("Clean files", text)
        self.assertIn("Edit files", text)
        self.assertIn("| full | before | 4 | 1 |", text)
        self.assertIn("| full | 2 | 0 | Next classes", text)
        self.assertIn("| full | 2 | 0 | Metaspace KiB | 4.00 | 4.00 |", text)
        self.assertIn("| full | 2 | 0 | Compressed Class Space KiB | -1.00 | -1.00 |", text)
        self.assertIn("| full | 2 | 0 | Live heap KiB | 0.03 | 0.03 |", text)
        trials["after"]["memory"][0]["opened"] = 1
        with self.assertRaises(ValueError):
            report(data)

    def test_probe_rejects_stale_jar_and_restores_the_model(self):
        from test_compiler_memory import SAMPLE
        with self.assertRaisesRegex(ValueError, "unchanged"):
            self.prepare(stale=True)
        self.assertIn("number + delta", (self.projects["before"] / SAMPLE).read_text())

    def test_probe_rejects_multiple_invalidations_and_restores_the_model(self):
        from test_compiler_memory import SAMPLE
        with self.assertRaisesRegex(ValueError, "incremental Sample.kt edit only"):
            self.prepare(repeated=True)
        self.assertIn("number + delta", (self.projects["before"] / SAMPLE).read_text())
