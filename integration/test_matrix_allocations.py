from pathlib import Path
import tempfile
from compare_budgets import runtime_rows
import unittest

import matrix_allocations as mx
from benchmark_runtime_pair import schedule


class MatrixAllocationsTest(unittest.TestCase):
    def setUp(self):
        self.profile = "smoke"
        self.trial = ["audit", "after", "reflekt", "invokePair-32-4", "0", "a" * 64]

    def rows(self, workers=4, count=1024, cells=(0, 2048)):
        return "\n".join(f"{i + 11} 4096 0 327680 {count} " + " ".join(map(str, cells)) for i in range(workers))

    def observe(self, trial, rows, settings=None):
        params = settings if settings is not None else mx.batches(self.trial[3], self.profile)
        header = " ".join([*trial, *map(str, params)])
        return mx.allocation(header + "\n" + rows + "\n", self.trial, self.profile)

    def test_every_primitive_control_is_empty_including_during_class_linking(self):
        import subprocess
        from hashlib import sha256
        from zipfile import ZipFile

        with tempfile.TemporaryDirectory() as work:
            folder = Path(work)
            subprocess.run(["javac", "--release", "17", "-g:none", "-proc:none", "-d", folder,
                            mx.SOURCES / "CallerAllocation.java", mx.SOURCES / "test/Calibration.java"], check=True)
            jar = folder / "control.jar"
            with ZipFile(jar, "w") as archive:
                for file in folder.rglob("*.class"):
                    archive.write(file, file.relative_to(folder))
            trial = ["control", "after", "dummy", "invokePair-1-1", "0"]
            controls = mx.batches(trial[3], self.profile)
            text = subprocess.check_output([*mx.JAVA, "-cp", jar, "perf.Calibration", *trial,
                                            *map(str, controls)], text=True, timeout=30)
            self.assertEqual(0, mx.allocation(text, [*trial, sha256(jar.read_bytes()).hexdigest()], self.profile))

    def test_all_workers_contribute_equally_and_a_fork_is_the_sampling_unit(self):
        self.assertEqual(1, self.observe(self.trial, self.rows()))
        rows = self.rows().replace("11 4096 0 327680 1024 0 2048", "11 4096 0 327680 1024 8192 2048")
        self.assertEqual(2, self.observe(self.trial, rows))

    def test_each_counter_belongs_to_a_unique_caller(self):
        rows = self.rows()
        for bad in (self.rows(3), self.rows(5), self.rows(count=4096),
                    rows.replace("13 4096", "11 4096"), rows.replace("13 4096", "0 4096"),
                    rows.replace("4096 0", "4096 1", 1), rows.replace("327680", "1", 1),
                    self.rows(cells=(-1, 0)), self.rows(cells=(0,)), self.rows(cells=(0, 1, 0))):
            with self.subTest(rows=bad), self.assertRaises(ValueError):
                self.observe(self.trial, bad)

    def test_crossed_revisions_workloads_forks_and_bytecode_are_rejected(self):
        for i in range(len(self.trial)):
            changed = self.trial.copy()
            changed[i] += "1"
            with self.subTest(field=i), self.assertRaises(ValueError):
                self.observe(changed, self.rows())

    def test_every_worker_traverses_the_entire_receiver_set(self):
        self.trial[3] = "invokePair-1024-16"
        self.assertEqual(1, self.observe(self.trial, self.rows(16)))
        with self.assertRaises(ValueError):
            self.observe(self.trial, self.rows(16, 256))
        self.trial[3] = "findFunction"
        self.assertEqual(.25, self.observe(self.trial, self.rows(1, 4096)))

    def test_more_counters_do_not_change_jmh_schedules(self):
        for suite, selection in (("cache", "cache-1024"), ("handles", "handles")):
            before = schedule(suite, "standard", 4, selection=selection)
            self.assertEqual(before, schedule(suite, "standard", 7, selection=selection))
            if suite == "cache":
                self.assertEqual(before, schedule(suite, "standard", 8, selection=selection))
            else:
                with self.assertRaises(ValueError):
                    schedule(suite, "standard", 8, selection=selection)
            for invalid in (5, 6, 9, 7.0, 8.0):
                with self.assertRaises(ValueError):
                    schedule(suite, "standard", invalid, selection=selection)
        for suite, selection in (("api", "defaults"), ("cache", None), ("generic", "generic")):
            with self.assertRaises(ValueError):
                schedule(suite, "standard", 7, selection=selection)
        self.assertEqual(schedule("cache", "standard", 4), schedule("cache", "standard", 8))

    def test_driver_lineage_and_all_trial_files_are_rechecked_before_scoring(self):
        with tempfile.TemporaryDirectory() as work:
            folder = Path(work) / "after" / "cache"
            classes = folder / "caller/perf"
            classes.mkdir(parents=True)
            driver = classes / "CallerAllocation.class"
            driver.write_bytes(b"probe")
            (classes / "CallerWork.class").write_bytes(b"workload")
            engine, name = self.trial[2:4]
            data = dict(caller=mx.settings(folder, "cache", self.profile), dirty=False, suite="cache",
                        classpathProtocol=mx.CLASSPATH_PROTOCOL, runtimePair=self.trial[0],
                        artifacts={engine: dict(classpath=[dict(sha256=self.trial[-1])])})

            def read():
                return mx.read(folder, "after", data, self.profile, [engine], [name], 2)

            paths = []
            for fork in range(2):
                out = folder / "forks" / str(fork)
                out.mkdir(parents=True)
                header = " ".join([*mx.header(data, "after", engine, name, fork),
                                   *map(str, mx.batches(name, self.profile))])
                (out / f"{engine}-{name}.json").write_text("[]")
                target = out / f"{engine}-{name}.mx"
                target.write_text(header + "\n" + self.rows(cells=(0, 2048 * fork)) + "\n")
                paths.append(target)
            self.assertEqual({(engine, name): [0, 1]}, read())
            one = paths[1].read_text()
            paths[1].write_text(paths[0].read_text())
            with self.assertRaises(ValueError):
                read()
            paths[1].unlink()
            with self.assertRaises(ValueError):
                read()
            paths[1].write_text(one)
            extra = paths[0].with_suffix(".extra")
            extra.write_text(one)
            with self.assertRaises(ValueError):
                read()
            extra.unlink()
            driver.write_bytes(b"replacement")
            with self.assertRaises(ValueError):
                read()

    def test_workload_identity_and_controls_are_inside_the_raw_receipt(self):
        good = (4, 1024, 2, 2)
        self.assertEqual(1, self.observe(self.trial, self.rows(), good))
        for changed in ((), (3, 1024, 2, 2), (4, 2048, 2, 2), (4, 1024, 1, 2), (4, 1024, 2, 1)):
            with self.subTest(settings=changed), self.assertRaises(ValueError):
                self.observe(self.trial, self.rows(), changed)

    def test_a_missing_probe_or_replaced_driver_cannot_pass_as_a_matched_pair(self):
        before = dict(startupProtocol=mx.PROTOCOL, runtimePair="audit", probe={"class": "one"})
        for after in (dict(before, probe={"class": "two"}), dict(before, probe=None)):
            with self.assertRaisesRegex(ValueError, "caller probes"):
                runtime_rows(before, after, "smoke", selection="cache-32")
