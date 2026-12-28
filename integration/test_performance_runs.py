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
        if suite == "primary":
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
