"""The offline packet must correspond to the same candidate and the selected CI jobs."""
import hashlib
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
from zipfile import ZipFile

import performance_runs as runs

HEAD = "a" * 40


def receipt(suite="primary", *, met=True):
    workflow, jobs = runs.plan(suite, 1)
    result = "success" if met else "failure"
    repo = dict(full_name="Heapy/reflekt", id=21)
    run = dict(id=45, run_attempt=1, path=f".github/workflows/{workflow}.yml", event="workflow_dispatch",
               head_branch="master", head_sha=HEAD, status="completed", conclusion=result,
               repository=repo, head_repository=repo)
    details = []
    artifacts = []
    for i, (name, outputs) in enumerate(jobs.items()):
        steps = [dict(name="Run actions/upload-artifact@12345", conclusion="success")]
        if suite in runs.GATED:
            steps.append(dict(name=runs.GATE, conclusion=result))
        details.append(dict(id=87+i, run_id=45, run_attempt=1, head_sha=HEAD, name=name,
                            runner_name=f"host{i}", status="completed", conclusion=result, steps=steps,
                            started_at="2026-01-01T10:00:00Z", completed_at="2026-01-01T11:00:00Z"))
        for output in outputs:
            artifacts.append(dict(id=35+len(artifacts), name=output, size_in_bytes=345, digest="sha256:" + "1"*64,
                                  created_at="2026-01-01T10:55:00Z", expired=False,
                                  workflow_run=dict(id=45, head_sha=HEAD, head_branch="master",
                                                    repository_id=21, head_repository_id=21)))
    return dict(run=run, jobs=details, artifacts=artifacts)


class ArchiveProvenanceTest(unittest.TestCase):
    def test_collection_keeps_the_complete_verified_payload_after_the_process_reaches_eof(self):
        with tempfile.TemporaryDirectory() as work:
            root = Path(work)
            source = root / "observations.zip"
            with ZipFile(source, "w") as archive:
                archive.writestr("run.log", "10 ns/op")
            data = receipt("large")
            data["artifacts"][0].update(size_in_bytes=source.stat().st_size, digest="sha256:" + runs.digest(source))
            api = [data["run"], {"jobs": data["jobs"]}, {"artifacts": data["artifacts"]}]

            def download(command, *, stdout, check):
                os.write(stdout.fileno(), source.read_bytes())

            with patch.object(runs, "github", side_effect=api * 2), patch.object(
                    runs.subprocess, "run", side_effect=download) as fetch:
                folder = root / "large"
                runs.acquire(folder, "large", 45, HEAD)
                self.assertEqual(source.read_bytes(), (folder / "large-standard.zip").read_bytes())
                runs.acquire(folder, "large", 45, HEAD)
                fetch.assert_called_once()
            runs.restore(folder, root / "decoded", "large", 45, HEAD)
            self.assertEqual("10 ns/op", (root / "decoded/large-standard/run.log").read_text())

    def test_observations_do_not_claim_that_a_gate_was_executed(self):
        for suite in ("metadata", "memory", "memory-daemon", "matrix", "large", "jit", "dex", "comparison"):
            with self.subTest(suite=suite):
                self.assertIsNone(runs.validate(receipt(suite), suite, 45, HEAD)["gatePassed"])

    def test_scope_all_requires_every_job_and_its_own_gate_even_when_the_run_failed(self):
        scopes = ("all", "adapters", "focus", "generic", "misses", "handles",
                  "cache-1", "cache-32", "cache-256", "cache-1024")
        data = receipt("all")
        self.assertEqual({f"compare ({scope})" for scope in scopes}, {j["name"] for j in data["jobs"]})
        self.assertTrue(runs.validate(data, "all", 45, HEAD)["gatePassed"])
        failed, = (job for job in data["jobs"] if job["name"] == "compare (cache-256)")
        failed["conclusion"] = failed["steps"][-1]["conclusion"] = "failure"
        with self.assertRaises(ValueError):
            runs.validate(data, "all", 45, HEAD)
        data["run"]["conclusion"] = "failure"
        stamp = runs.validate(data, "all", 45, HEAD)
        self.assertFalse(stamp["gatePassed"])
        by_scope = {a["scope"]: a["gatePassed"] for a in stamp["artifacts"]}
        self.assertEqual({s: s != "cache-256" for s in scopes}, by_scope)
        failed["steps"][-1]["name"] = "Compilation"
        with self.assertRaises(ValueError):
            runs.validate(data, "all", 45, HEAD)
        incomplete = receipt("all")
        incomplete["jobs"] = [j for j in incomplete["jobs"] if j["name"] != "compare (cache-256)"]
        incomplete["artifacts"] = [a for a in incomplete["artifacts"] if a["name"] != "budgets-cache-256-standard"]
        for broken in (incomplete, receipt("primary")):
            with self.assertRaises(ValueError):
                runs.validate(broken, "all", 45, HEAD)
        data = receipt("all")
        data["run"]["conclusion"] = "failure"
        with self.assertRaises(ValueError):
            runs.validate(data, "all", 45, HEAD)
        data = receipt("all")
        data["jobs"][-1]["id"] = data["jobs"][0]["id"]
        with self.assertRaises(ValueError):
            runs.validate(data, "all", 45, HEAD)

    def test_primary_alone_cannot_replace_the_complete_budget_matrix(self):
        others = [f"{s}={200+i}" for i, s in enumerate(runs.SUITES) if s not in ("primary", "all")]
        with self.assertRaises(ValueError):
            runs.select(["primary=1", *others])
        with self.assertRaises(ValueError):
            runs.select(["primary=1", "all=2"], partial=True)
        self.assertEqual({"primary": 1}, runs.select(["primary=1"], partial=True))

    def test_strict_repeats_cover_only_distinct_workloads_from_the_first_run(self):
        primary = {"primary": 10}
        full = {"all": 10, "matrix": 11}
        self.assertEqual({"primary": 12}, runs.repetitions(primary, ["primary=12"]))
        self.assertEqual({"all": 13}, runs.repetitions(full, ["all=13"]))
        specs = ["primary=12", "focus=13", "cache=14", "handles=15", "adapters=16", "generic=17", "misses=18"]
        repeats = runs.repetitions(full, specs)
        self.assertCountEqual([key for group in repeats for key in runs.GATED[group]], runs.BUDGETS)
        for original, invalid in ((primary, ["cache=12"]), (primary, ["all=12"]), ({"memory": 10}, ["primary=12"]),
                                  (full, ["focus=11"]), (full, ["cache=10"]), (full, ["handles=12", "cache=12"]),
                                  (full, ["all=12", "cache=13"]), (full, ["focus=12", "focus=13"]),
                                  (full, ["matrix=12"]), (full, ["cache-32=12"]), (full, ["misses=0"])):
            with self.subTest(original=original, invalid=invalid), self.assertRaises(ValueError):
                runs.repetitions(original, invalid)
        with self.assertRaises(ValueError):
            runs.select(["cache=12"], partial=True)

    def test_cache_repeat_requires_four_uploads_with_verified_gates(self):
        batch = receipt("cache", met=False)
        stamp = runs.validate(batch, "cache", 45, HEAD)
        self.assertEqual({a["scope"] for a in stamp["artifacts"]}, {"cache-1", "cache-32", "cache-256", "cache-1024"})
        self.assertFalse(any(a["gatePassed"] for a in stamp["artifacts"]))
        with self.assertRaises(ValueError):
            runs.validate(batch, "all", 45, HEAD)
        batch["jobs"][-1]["steps"][-1]["name"] = "Build failed"
        with self.assertRaises(ValueError):
            runs.validate(batch, "cache", 45, HEAD)
        for job in ("focus", "handles", "generic", "misses", "adapters"):
            proof = receipt(job)
            self.assertTrue(runs.validate(proof, job, 45, HEAD)["gatePassed"])
            proof["jobs"][0]["steps"].pop()
            with self.subTest(job=job), self.assertRaises(ValueError):
                runs.validate(proof, job, 45, HEAD)

    def test_record_budget_failure_only_after_the_collection_and_upload(self):
        for met in (True, False):
            with self.subTest(met=met):
                item = runs.validate(receipt(met=met), "primary", 45, HEAD)
                self.assertEqual(met, item["gatePassed"])
                self.assertEqual(["budgets-all-standard"], [a["name"] for a in item["artifacts"]])
        for failure in ("before", "upload", "unexpected", "skipped", "not strict", "run", "missing step"):
            data = receipt(met=False)
            job = data["jobs"][0]
            if failure == "before":
                job["steps"].reverse()
            elif failure == "upload":
                job["steps"][0]["conclusion"] = "failure"
            elif failure == "unexpected":
                job["steps"][1]["name"] = "Collect measurements"
            elif failure == "skipped":
                job["steps"][1]["conclusion"] = "skipped"
            elif failure == "not strict":
                data = receipt()
                data["jobs"][0]["steps"][-1]["conclusion"] = "skipped"
            elif failure == "run":
                data["run"]["conclusion"] = "cancelled"
            else:
                job["steps"].pop()
            with self.subTest(failure=failure), self.assertRaises(ValueError):
                runs.validate(data, "primary", 45, HEAD)

    def test_same_commit_is_required_across_both_android_jobs_and_all_three_comparison_archives(self):
        for suite, count in (("dex", 2), ("comparison", 3)):
            self.assertEqual(count, len(runs.validate(receipt(suite), suite, 45, HEAD)["artifacts"]))
            for mutation in ("sha", "fork", "id", "branch", "busy", "job", "run", "name", "path", "attempt",
                             "runner", "duplicate", "absent", "zip", "digest", "prior", "origin", "expired"):
                data = receipt(suite)
                run, job, artifact = data["run"], data["jobs"][-1], data["artifacts"][-1]
                if mutation == "duplicate":
                    data["artifacts"].append(artifact)
                elif mutation == "absent":
                    data["artifacts"].pop()
                else:
                    obj, key, value = {
                        "sha": (run, "head_sha", "b"*40), "fork": (run, "head_repository", dict(id=2, full_name="other/repo")),
                        "id": (run, "id", 1), "branch": (run, "head_branch", "feature"), "busy": (job, "status", "queued"),
                        "job": (job, "head_sha", "c"*40), "run": (job, "run_id", 9),
                        "name": (job, "name", "other"), "path": (run, "path", ".github/workflows/other.yml"),
                        "attempt": (job, "run_attempt", 5), "runner": (job, "runner_name", ""),
                        "zip": (artifact, "name", "bad.zip"), "digest": (artifact, "digest", "md5:bad"),
                        "prior": (artifact, "created_at", "2026-01-01T08:30:00Z"),
                        "origin": (artifact["workflow_run"], "repository_id", 12), "expired": (artifact, "expired", True),
                    }[mutation]
                    obj[key] = value
                with self.subTest(suite=suite, mutation=mutation), self.assertRaises(ValueError):
                    runs.validate(data, suite, 45, HEAD)

    def test_a_replay_cannot_swap_archives_or_overwrite_extracted_results(self):
        with tempfile.TemporaryDirectory() as work:
            folder = Path(work)
            path = folder / "test.zip"
            for member in ("logs/interval.json", "../wrong", "/outside", "logs/../../wrong", "mixed\\name"):
                with ZipFile(path, "w") as archive:
                    archive.writestr(member, b"[1, 2, 3]")
                entry = dict(name="test", id=34, digest="sha256:"+hashlib.sha256(path.read_bytes()).hexdigest(),
                             size_in_bytes=path.stat().st_size)
                dest = folder / "check"
                if member.startswith("logs/i"):
                    runs.unpack(path, dest, entry)
                    self.assertEqual("[1, 2, 3]", (dest / member).read_text())
                    with self.assertRaises(ValueError):
                        runs.unpack(path, dest, entry)
                    for key, value in (("size_in_bytes", 0), ("digest", "sha256:"+"0"*64)):
                        with self.assertRaises(ValueError):
                            runs.unpack(path, folder / key, dict(entry, **{key: value}))
                else:
                    with self.assertRaises(ValueError):
                        runs.unpack(path, folder / "bad", entry)

    def test_observations_cannot_stand_in_for_missing_candidate_evidence(self):
        complete = [f"{key}={101+i}" for i, key in enumerate(runs.SUITES)]
        self.assertEqual(len(runs.SUITES), len(runs.select(complete)))
        for broken in (complete[1:], complete+[complete[0]], ["other=1", *complete], [*complete, "primary=5"],
                       [*complete[:-1], runs.SUITES[-1]+"=101"], [*complete[:-1], runs.SUITES[-1]+"=x"]):
            with self.assertRaises(ValueError):
                runs.select(broken)
        self.assertEqual({"jit": 31}, runs.select(["jit=31"], partial=True))
