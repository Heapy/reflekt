from copy import deepcopy
from pathlib import Path
import tempfile
import unittest

import allocation_diagnostics as diagnostics


def process_evidence(i, suite, op, tag, jar="sample.jar"):
    caller = "perf.Route" if suite == "dispatch" else "perf.Workload"
    targets = [f"perf.Handler{j}" for j in range(32)] if suite == "dispatch" else ["perf.Sample"]
    log = [f"[{i}][gc] Using G1", f"[{i}][class,load] {caller} source: file:/app/{jar}",
           f"[{i}][jit,compilation] 100   3  {caller}::{op} (17 bytes)",
           f"[{i}][jit,inlining]   @ 9   {caller}::{op} (17 bytes)   inline (hot)",
           f"[{i}][gc] GC(0) Pause Young (Normal) (G1 Evacuation Pause) 12M->3M(256M) 1.250ms",
           f"[{i}][gc,heap,exit] Heap", f"[{i}][gc,heap,exit]   class space used 1M"]
    actual = ["4096 0 327680 262144 0 0 0 0 0 0", f"{i} {tag}"]
    for j, name in enumerate(targets):
        body = f"perf.ReflektIndex_{j:024x}$$Lambda$" + str(j) + "/0x1234"
        actual.append(f"{name} Wrapper {body}")
        log.extend([f"[{i}][class,load] {name} source: file:/app/{jar}",
                    f"[{i}][class,load] {body} source: perf.ReflektIndex_{j:024x}"])
    log.append(f"[{i}][class,load] perf.AllocationTargets$Completed source: file:/app/{jar}")
    return log, actual


class DiagnosticTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.record = {
            "profile": "standard",
            "revisions": {"before": {"revision": "a" * 40}, "after": {"revision": "b" * 40}},
            "classpaths": {s: {e: {p: [{"name": "sample.jar", "sha256": e + p}]
                                    for p in ("before", "after")} for e in ("reflekt", "reflektLite")}
                           for s in ("api", "dispatch")},
        }
        for i, key in enumerate(diagnostics.cases(), start=1):
            side, suite, engine, op = key
            tag = diagnostics.identity(self.record, *key)
            log, actual = process_evidence(i, suite, op, tag)
            self.write(key, ".inlining.log", log)
            self.write(key, ".targets", actual)
        self.key = ("before", "dispatch", "reflektLite", "read")
        self.base = self.root / "-".join(self.key)

    def write(self, key, suffix, lines):
        (self.root / ("-".join(key) + suffix)).write_text("\n".join(lines) + "\n")

    def test_exact_matrix_and_independent_target_classes(self):
        rows = diagnostics.collect(self.root, self.record)
        self.assertEqual(len(rows), 32)
        row = rows[self.base.name]
        self.assertEqual((row["receivers"], row["handles"], row["bodies"]), (32, 1, 32))
        self.assertEqual({"Young": 1}, row["pauses"])
        self.assertEqual({"9 inline (hot)": 1}, row["callsites"])
        self.assertIn("perf.Route::read", row["site"])
        self.assertEqual("a" * 40, row["revision"])

    def test_no_collection_or_inlining_is_a_valid_observation(self):
        path = self.base.with_suffix(".inlining.log")
        raw = path.read_text().replace("inline (hot)", "virtual call")
        path.write_text("\n".join(x for x in raw.splitlines() if "GC(0)" not in x) + "\n")
        row = diagnostics.collect(self.root, self.record)[self.base.name]
        self.assertEqual({}, row["pauses"])
        self.assertEqual({"9 virtual call": 1}, row["callsites"])

    def test_reject_missing_truncated_or_foreign_evidence(self):
        for suffix, tokens in ((".inlining.log", ("Using G1", "jit,inlining", "jit,compilation", "class space",
                                                "perf.Handler31", "1.250ms", "sample.jar")),
                               (".targets", ("327680", "262144", "Handler31", "Lambda$31"))):
            path = self.base.with_suffix(suffix)
            raw = path.read_text()
            path.unlink()
            with self.assertRaises(ValueError):
                diagnostics.collect(self.root, self.record)
            for changed in ("", *(raw.replace(token, "?") for token in tokens)):
                with self.subTest(suffix=suffix, changed=changed[:20]), self.assertRaises(ValueError):
                    path.write_text(changed)
                    diagnostics.collect(self.root, self.record)
            path.write_text(raw)

    def test_a_body_first_loaded_during_independent_inspection_cannot_count(self):
        path = self.base.with_suffix(".inlining.log")
        log = path.read_text().splitlines()
        for changed in (log[:-1], [*log[:-2], log[-1], log[-2]]):
            self.write(self.key, ".inlining.log", changed)
            with self.assertRaises(ValueError):
                diagnostics.collect(self.root, self.record)

    def test_wrong_owner_and_duplicate_bodies(self):
        rows = self.base.with_suffix(".targets").read_text().splitlines()
        for bad in (rows[-2], rows[-1].split()[0] + " " + " ".join(rows[-2].split()[1:])):
            self.write(self.key, ".targets", [*rows[:-1], bad])
            with self.assertRaises(ValueError):
                diagnostics.collect(self.root, self.record)

    def test_swap_between_revisions_engines_or_calls(self):
        for slot, replacement in ((0, "after"), (1, "api"), (2, "reflekt"), (3, "invoke")):
            key = list(self.key)
            key[slot] = replacement
            other = self.root / "-".join(key)
            for suffix in (".inlining.log", ".targets"):
                path = self.base.with_suffix(suffix)
                raw = path.read_bytes()
                path.write_bytes(other.with_suffix(suffix).read_bytes())
                with self.subTest(key=key, suffix=suffix), self.assertRaises(ValueError):
                    diagnostics.collect(self.root, self.record)
                path.write_bytes(raw)

    def test_replay_recomputes_fingerprints_and_does_not_trust_summary(self):
        self.record["diagnostics"] = diagnostics.collect(self.root, self.record)
        diagnostics.verify(self.root, self.record)
        for key in ("revisions", "classpaths", "diagnostics"):
            changed = deepcopy(self.record)
            if key == "revisions":
                changed[key]["before"]["revision"] = "c" * 40
            elif key == "classpaths":
                changed[key]["dispatch"]["reflektLite"]["before"][0]["sha256"] = "other"
            else:
                changed[key][self.base.name]["bodies"] = 1
            with self.assertRaises(ValueError):
                diagnostics.verify(self.root, changed)
        with self.base.with_suffix(".inlining.log").open("a") as log:
            log.write(f"[{self.record['diagnostics'][self.base.name]['pid']}][gc] benign append\n")
        with self.assertRaises(ValueError):
            diagnostics.verify(self.root, self.record)
