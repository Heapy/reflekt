import copy
from contextlib import redirect_stdout
from io import StringIO
import json
from pathlib import Path
import re
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

import compiler_audit
import compiler_campaign
from compiler_campaign import aggregate, merge, part_folder, replay, selection
from compiler_mutation.evidence import classify, controls, decide, read, save
from compiler_mutation.plan import VERSIONS, digest, file_hash
from compiler_mutation.runner import SOURCES, report


def trace(percentage="0.0%"):
    lines = ["info: reflekt compilation report: calls=2 constants=0 direct=0 standard=0 indexed=0 fallback=0 "
             f"unsupported=2 supportedCoverage={percentage}"]
    for number, name in enumerate(("getDeclaredMethod", "getName"), 1):
        site = f"src/Program.kt:{number}:8: info: reflekt"
        lines.extend([f"{site} decision {number} JAVA|java.lang.Class|java.lang.Class|FUNCTION|{name}|0||"
                      "kotlin.String|false Unsupported risk=true",
                      f"{site} REPORT: {name} (unsupported operation requires JVM reflection)"])
    return "\n".join(lines) + "\n"


def response(changed=(), scenario=None):
    names = re.findall(r'\bprobe\("([^"]+)"\)', SOURCES[-1].read_text())
    return "".join(f"sample|{name}|{reject}|1|1|{value}\n" for name in names if scenario in (None, name)
                   for reject, value in (("false", "different" if name in changed else "same"), ("true", "RECEIVER")))


def receipt(folder, *, marked=False, changed=(), scenario=None, percentage="0.0%", compiler=None, noise=""):
    folder.mkdir(parents=True)
    (folder / "compiler.log").write_text(("Reflekt mutation site 0\n" if marked else "") +
                                         (trace(percentage) if compiler is None else compiler))
    (folder / "application.log").write_text(response(changed) + noise)
    row = dict(compile=0, application=0, classes="artifact", timeout=None)
    if scenario:
        row.update(scenario=scenario, control=0, mutated=0)
        (folder / "control.log").write_text(response(scenario=scenario))
        (folder / "mutated.log").write_text(response(changed, scenario))
    row["logs"] = {p.name: file_hash(p) for p in folder.glob("*.log")}
    save(folder / "receipt.json", row)


class EvidenceTest(unittest.TestCase):
    def test_multi_probe_uses_the_same_receiver_identity_as_each_named_sample(self):
        source = next(p for p in SOURCES if p.name == "Program.kt").read_text()
        parts = re.split(r'^    probe\("([^"]+)"\)', source, flags=re.M)
        probes = parts[1::2]
        self.assertTrue(probes)
        self.assertEqual(len(probes), len(set(probes)))
        for name, body in zip(probes, parts[2::2], strict=True):
            identifiers = re.findall(r'\bobserve\(.*?, "([^"]+)", [0-9]+\)', body)
            self.assertEqual([name], identifiers, name)

    def setUp(self):
        temp = TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.names = sorted(re.findall(r'\bprobe\("([^"]+)"\)', SOURCES[-1].read_text())[:2])

    def test_percentage_alone_requires_a_complete_report_and_an_identical_repeat(self):
        receipt(self.root / "control")
        receipt(self.root / "marked", marked=True, percentage="n/a")
        receipt(self.root / "plain", percentage="n/a")
        base = read(self.root / "control", "control")
        trial = read(self.root / "marked", "marked", 0)
        self.assertEqual(trial["status"], "ok")
        self.assertEqual(trial["java"], base["java"])
        self.assertNotEqual(trial["coverage"], base["coverage"])
        with self.assertRaises(ValueError):
            report(trace("n/a"))
        self.assertEqual(classify(base, trial), {"status": "repeat", "scenario": None})
        result = classify(base, trial, read(self.root / "plain", "plain"))
        self.assertEqual(result["status"], "killed")
        self.assertEqual(list(result["witnesses"]), ["REPORT.supportedCoverage"])
        self.assertEqual(classify(base, trial, base)["status"], "unstable")
        receipt(self.root / "wrong", marked=True, percentage="45.0%")
        wrong = read(self.root / "wrong", "marked", 0)
        self.assertEqual(wrong["status"], "ok")
        self.assertEqual(wrong["coverage"], dict(expected="0.0%", actual="45.0%"))
        self.assertEqual(classify(base, wrong, read(self.root / "plain", "plain"))["status"], "unstable")

    def test_percentage_mismatch_never_hides_a_second_error(self):
        text = trace("n/a")
        for i, bad in enumerate((text.replace("n/a", "noise"), text.replace("calls=2", "calls=1"),
                                 text.replace("n/a", "100.1%"), text.replace("n/a", "00.0%"),
                                 text.replace("decision 2", "decision 3"), text.rsplit("\n", 2)[0],
                                 text.replace("src/Program.kt:2:8: info: reflekt REPORT", "other/Program.kt:2:8: info: reflekt REPORT"),
                                 text.replace("2:8: info: reflekt REPORT", "2:7: info: reflekt REPORT"),
                                 text + text.splitlines()[0])):
            path = self.root / str(i)
            receipt(path, marked=True, compiler=bad)
            self.assertEqual(read(path, "marked", 0)["status"], "report_error", bad)

    def test_unparseable_application_output_keeps_the_receipt_and_fails_controls(self):
        receipt(self.root / "oracle")
        receipt(self.root / "control")
        receipt(self.root / "coverage", marked=True, noise="unexpected JVM warning\n")
        self.assertEqual(read(self.root / "coverage", "coverage")["status"], "harness_error")
        with self.assertRaises(ValueError):
            controls(self.root, 1)
        receipt(self.root / "marked", marked=True, noise="unexpected JVM warning\n")
        self.assertEqual(read(self.root / "marked", "marked", 0)["status"], "harness_error")
        plain = self.root / "plain"
        receipt(plain, scenario=self.names[0])
        (plain / "mutated.log").write_text("noise\n")
        row = json.loads((plain / "receipt.json").read_text())
        row["logs"]["mutated.log"] = file_hash(plain / "mutated.log")
        save(plain / "receipt.json", row)
        self.assertEqual(read(plain, "plain")["status"], "harness_error")

    def test_bad_audit_observation_keeps_its_log(self):
        path = self.root / "bad"
        path.mkdir()
        (path / "application.log").write_text("noise\n")
        with patch.object(compiler_audit, "observe", side_effect=lambda *args: compiler_audit.sample("noise", "test|1")):
            result = compiler_audit.attempt({}, path, "classes", None, [])
        self.assertEqual(result["status"], "harness_error")
        record = json.loads((path / "receipt.json").read_text())
        self.assertEqual(record["logs"]["application.log"], file_hash(path / "application.log"))
        with self.assertRaises(ValueError):
            compiler_audit.baseline("classes", result, result, result, 1)

    def marked_trials(self):
        plan = dict(selected=["candidate"], execution={"timeout": 90, "java": "JDK A"})
        folder = part_folder(self.root, 0, 1)
        changes = dict(zip(VERSIONS, (self.names, self.names[1:]), strict=True))
        for version in VERSIONS:
            target = folder / version
            for phase in ("oracle", "control", "coverage"):
                receipt(target / phase, marked=phase == "coverage")
            receipt(target / "candidate/marked", marked=True, changed=changes[version])
        return plan, folder, changes

    def replay_changes(self, repeated):
        plan, folder, changes = self.marked_trials()
        for version, scenario in zip(VERSIONS, repeated, strict=True):
            receipt(folder / version / "candidate/plain", changed=changes[version], scenario=scenario)
        return replay(plan, self.root, 0, 1)["rows"][0]

    def test_both_compilers_confirm_the_same_observation(self):
        common = self.names[1]
        row = self.replay_changes([common, common])
        self.assertEqual(row["status"], "killed")
        for v in VERSIONS:
            self.assertEqual(list(row["versions"][v]["witnesses"]), [common + "/false"])

    def test_a_common_observation_cannot_be_credited_if_one_version_repeated_a_different_scenario(self):
        self.assertNotEqual(self.replay_changes(self.names)["status"], "killed")

    def test_live_and_replayed_trials_isolate_the_same_key(self):
        plan, folder, changes = self.marked_trials()
        baseline = {version: controls(folder / version, 1) for version in VERSIONS}

        def repeat(version, plain, scenario):
            self.assertEqual(scenario, self.names[1])
            receipt(plain, changed=changes[version], scenario=scenario)

        observed = decide(folder, baseline, 0, "candidate", repeat=repeat)
        row = replay(plan, self.root, 0, 1)["rows"][0]
        self.assertEqual(row["versions"], observed)
        self.assertEqual(row["status"], "killed")

    def test_first_shared_name_loses_to_a_later_exact_response(self):
        plan = dict(selected=["candidate"], execution={"timeout": 90, "java": "JDK A"})
        folder = part_folder(self.root, 0, 1)

        def variant(version, target, **kwargs):
            receipt(target, changed=self.names, **kwargs)
            if version == VERSIONS[-1]:
                log = target / "application.log"
                prefix = "sample|" + self.names[0] + "|false|1|1|"
                log.write_text(log.read_text().replace(prefix + "different", prefix + "other"))
                data = json.loads((target / "receipt.json").read_text())
                data["logs"][log.name] = file_hash(log)
                save(target / "receipt.json", data)

        for version in VERSIONS:
            for phase in ("oracle", "control", "coverage"):
                receipt(folder / version / phase, marked=phase == "coverage")
            variant(version, folder / version / "candidate/marked", marked=True)
        baseline = {version: controls(folder / version, 1) for version in VERSIONS}

        def repeat(version, plain, scenario):
            self.assertEqual(scenario, self.names[1])
            variant(version, plain, scenario=scenario)

        observed = decide(folder, baseline, 0, "candidate", repeat=repeat)
        row = replay(plan, self.root, 0, 1)["rows"][0]
        self.assertEqual(row["versions"], observed)
        self.assertEqual(row["status"], "killed")

    def test_census_replays_killed_and_uncovered_sites_and_only_gates_the_minimum(self):
        for killed, size, code, target_met in ((1, 5, 1, False), (2, 5, 0, False), (2, 2, 0, True)):
            out = self.root / f"{killed}-{size}"
            keys = list("abcde"[:size])
            sites = [dict(id=k, operation="branch", area="test", scope="body", targets={}, owner="Owner",
                          method="op", descriptor="()I", bytecode_line=1, opcode=1, occurrence=0) for k in keys]
            plan = dict(selected=keys, population="full", compiler="jar", versions=list(VERSIONS),
                        execution={"timeout": 90, "java": "JDK A"}, sites=sites)
            folder = part_folder(out, 0, 1)
            markers = [f"Reflekt mutation site {i}\n" for i in range(killed)]
            for version in VERSIONS:
                root = folder / version
                receipt(root / "oracle")
                receipt(root / "control")
                receipt(root / "coverage", compiler="".join(markers) + trace())
                for key, marker in zip(keys[:killed], markers, strict=True):
                    receipt(root / key / "marked", compiler=marker + trace("n/a"))
                    receipt(root / key / "plain", percentage="n/a")
            save(folder / "part.json", replay(plan, out, 0, 1))
            with redirect_stdout(StringIO()):
                self.assertEqual(merge(plan, out, 1, False), 0)
                self.assertEqual(merge(plan, out, 1, True), code)
            summary = json.loads((out / "summary.json").read_text())
            grade = summary["current_score"]
            self.assertEqual((grade["passed"], grade["target_met"]), (code == 0, target_met))
            self.assertEqual((grade["denominator"], grade["killed"]), (size, killed))
            self.assertEqual(summary["result"]["uncovered"], size - killed)

    def test_malformed_trial_leaves_other_results_and_fails_the_merge(self):
        plan = dict(selected=["a", "b"], population="pilot", compiler="jar",
                    execution={"timeout": 90, "java": "JDK A"},
                    sites=[dict(id=k, operation="branch", area="test", scope="body", targets={}, owner="Owner",
                                method="op", descriptor="()I", bytecode_line=1, opcode=1, occurrence=0)
                           for k in ("a", "b")])
        folder = part_folder(self.root, 0, 1)
        for version in VERSIONS:
            target = folder / version
            receipt(target / "oracle")
            receipt(target / "control")
            receipt(target / "coverage", marked=True, compiler="Reflekt mutation site 1\n" + trace())
            receipt(target / "a/marked", marked=True, noise="unexpected JVM warning\n")
            receipt(target / "b/marked", compiler="Reflekt mutation site 1\n" + trace())
        part = replay(plan, self.root, 0, 1)
        self.assertEqual([r["status"] for r in part["rows"]], ["harness_error", "survived"])
        save(folder / "part.json", part)
        with redirect_stdout(StringIO()):
            self.assertEqual(merge(plan, self.root, 1, False), 1)
        summary = json.loads((self.root / "summary.json").read_text())
        self.assertEqual(summary["execution"], plan["execution"])
        result = summary["result"]
        self.assertEqual((result["denominator"], result["harness_error"], result["killed"]), (2, 1, 0))

    def test_runtime_identity_omits_local_paths_and_rejects_an_unidentified_jvm(self):
        execution = compiler_campaign.execution
        properties = {"java.runtime.version": "17.0.21+5", "java.vendor": "Vendor", "java.vm.name": "VM",
                      "java.vm.version": "17.0.21+5", "os.name": "OS", "os.arch": "arch"}
        output = "Picked up JAVA_TOOL_OPTIONS: -Dkey=private\njava.home = /worker/jdk\n" + "\n".join(
            f"    {key} = {value}" for key, value in properties.items()
        )
        with patch("compiler_campaign.subprocess.check_output", return_value=output):
            self.assertEqual(execution(15), dict(timeout=15, java=properties))
            for invalid in (False, 0, -1):
                with self.assertRaises(ValueError):
                    execution(invalid)
        with patch("compiler_campaign.subprocess.check_output", return_value="java.runtime.version = 17"):
            with self.assertRaises(ValueError):
                execution(15)

    def test_shards_require_the_same_timeout_and_jdk(self):
        execution = {"timeout": 90, "java": "JDK A"}
        plan = dict(selected=["a", "b"], execution=execution)
        parts = [dict(plan=digest(plan), controls="same", shards=2, index=i, execution=execution,
                      rows=[dict(id=k, status="uncovered", versions={v:dict(status="uncovered") for v in VERSIONS})
                            for k in selection(plan, i, 2).values()]) for i in range(2)]
        self.assertEqual(len(aggregate(plan, parts)), 2)
        for key, value in (("timeout", 10), ("java", "JDK B")):
            changed = copy.deepcopy(parts)
            changed[0]["execution"] = {**execution, key:value}
            with self.assertRaises(ValueError):
                aggregate(plan, changed)
        parts[0].pop("execution")
        with self.assertRaises(ValueError):
            aggregate(plan, parts)


if __name__ == "__main__":
    unittest.main()
