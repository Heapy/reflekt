from collections import Counter
import copy
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest import TestCase

from compiler_campaign import aggregate, merge, selection
from compiler_mutation.evidence import assessment, classify, combine, read, requirements, save, score
from compiler_mutation.plan import PILOT, VERSIONS, digest, file_hash, inventory, quotas, sample, write_selection
from compiler_mutation.runner import normalize, report, samples


class SelectionTest(TestCase):
    def test_stratification_uses_the_entire_population_before_probing(self):
        sizes = dict(analysis=817, generation=704, optimization=255, root=148,
                     recognition=112, symbols=69, diagnostics=40, resolution=31)
        expected = dict(analysis=48, generation=41, optimization=15, root=9,
                        recognition=7, symbols=4, diagnostics=2, resolution=2)
        self.assertEqual(quotas(sizes, PILOT), expected)
        sites = [dict(id=f"{area}-{i}", area=area, scope="body")
                 for area, n in sizes.items() for i in range(n)]
        all_rows = [dict(s, reached=False) for s in reversed(sites)]
        all_rows.append(dict(id="bridge", area="analysis", scope="synthetic", reached=True))
        ids = sample(sites, "pilot")
        self.assertEqual(ids, sample(all_rows, "pilot"))
        self.assertEqual(Counter(s["area"] for s in sites if s["id"] in ids), expected)
        self.assertCountEqual(sample(all_rows, "full"), [s["id"] for s in sites])
        with self.assertRaises(ValueError):
            quotas(sizes, sum(sizes.values()) + 1)

    def test_bytecode_mapping_pairs_version_sources_and_separates_same_line_candidates(self):
        owner = "io/heapy/reflekt/plugin/analysis/AccessorEmissionKt"
        with TemporaryDirectory() as work:
            folder = Path(work)
            lines = [f"{v}\t{owner}\temitsAccessor\t()Z\tbody\tAccessorEmission.kt\tboolean-return\t7\t172\t{i}\n"
                     for v in VERSIONS for i in (5, 9)]
            sites = folder / "sites.tsv"
            sites.write_text("".join(lines))
            rows = inventory(folder)
            self.assertEqual(len({r["id"] for r in rows}), 2)
            self.assertCountEqual([r["occurrence"] for r in rows], [0, 1])
            for row in rows:
                self.assertIn("k2421Main", row["targets"]["2.4.21"]["path"])
                self.assertIn("k250Main", row["targets"]["2.5.0"]["path"])
            for malformed in ("".join(lines[:-1]), "".join(lines).replace("\t7\t", "\t0\t"),
                              "".join(lines).replace("\t172\t", "\t154\t", 1)):
                sites.write_text(malformed)
                with self.assertRaises(ValueError):
                    inventory(folder)

    def test_devkit_actual_return_can_follow_a_version_specific_import(self):
        owner = "io/heapy/reflekt/plugin/generation/DefaultMemberVisitorKt"
        with TemporaryDirectory() as work:
            folder = Path(work)
            path = folder / "sites.tsv"
            lines = [f"{v}\t{owner}\tgetInternalEnumEntriesGetter\t()Z\tbody\tDefaultMemberVisitor.kt"
                     f"\tboolean-return\t{line}\t172\t3\n" for v, line in zip(VERSIONS, (6, 7))]
            path.write_text("".join(lines))
            site, = inventory(folder)
            self.assertEqual([6, 7], [site["targets"][v]["line"] for v in VERSIONS])
            self.assertEqual([6, 7], [site["targets"][v]["bytecode_line"] for v in VERSIONS])
            path.write_text("".join(reversed(lines)))
            self.assertEqual([site], inventory(folder))
            for other in (lines[1].replace("172\t3", "172\t4"), lines[1].replace("()Z", "(I)Z"),
                          lines[1].replace("boolean-return", "int-return"), lines[1].replace("\t7\t", "\t0\t")):
                path.write_text(lines[0] + other)
                with self.assertRaises(ValueError):
                    inventory(folder)
            for fault in ("".join(lines).replace("boolean-return", "null-test").replace("172", "199"),
                          "".join(lines + [row.replace("172\t3", "172\t4") for row in lines]),
                          "".join(lines).replace("generation/DefaultMemberVisitorKt", "symbols/CompilerSymbols")
                          .replace("DefaultMemberVisitor.kt", "CompilerSymbols.kt")):
                path.write_text(fault)
                with self.assertRaises(ValueError):
                    inventory(folder)

    def test_worker_keeps_every_coverage_point_and_only_materializes_its_own_mutants(self):
        plan = dict(selected=["a", "b", "c"], sites=[
            dict(id=key, owner="Example", method="test", descriptor="()I", opcode=172,
                 targets={v: dict(instruction=i) for v in VERSIONS})
            for i, key in enumerate(("a", "b", "c"))
        ])
        with TemporaryDirectory() as raw:
            file = Path(raw) / "selection.tsv"
            write_selection(plan, file, selection(plan, 1, 2))
            rows = [r.split("\t") for r in file.read_text().splitlines()]
            self.assertEqual([(r[0], int(r[6])) for r in rows], [(v, i) for i in range(3) for v in VERSIONS])
            self.assertEqual([int(r[7]) for r in rows], [0, 0, 1, 1, 0, 0])

    def test_shards_are_a_disjoint_partition(self):
        plan = dict(selected=[str(i) for i in range(13)])
        self.assertEqual({i:k for s in range(5) for i,k in selection(plan, s, 5).items()},
                         dict(enumerate(plan["selected"])))
        for args in ((0, 0), (0, 14), (3, 3), (-1, 3)):
            with self.assertRaises(ValueError):
                selection(plan, *args)


class ObservationTest(TestCase):
    def test_sample_witnesses_require_a_complete_successful_and_throwing_pair(self):
        program = 'probe("class.name") { /* body */ }'
        lines = ["sample|class.name|false|1|1|Sample", "sample|class.name|true|1|1|RECEIVER"]
        log = "\n".join(lines)
        self.assertEqual(samples(log, program)["class.name/false"], "1|1|Sample")
        for broken in (lines[0], log.replace("true", "false"), log.replace("class.name", "unrelated"),
                       log + "\nnoise", log + "\n" + log, log.replace("|1|1|", "|1|not-a-count|")):
            with self.assertRaises(ValueError):
                samples(broken, program)

    def test_diagnostics_use_complete_decision_trace_and_exact_source_locations(self):
        log = """info: reflekt compilation report: calls=1 constants=0 direct=0 standard=0 indexed=0 fallback=0 unsupported=1 supportedCoverage=0.0%
src/Program.kt:5:8: info: reflekt decision 1 JAVA|java.lang.Class|java.lang.Class|FUNCTION|getName|0||kotlin.String|false Unsupported risk=true
src/Program.kt:5:8: info: reflekt REPORT: getName (unsupported operation requires JVM reflection)"""
        self.assertIn("i: src/Program.kt:5:8 Reflekt decision", normalize(log))
        self.assertEqual(report(log)["diagnostics"], [["getName", "unsupported operation requires JVM reflection"]])
        for bad in (log.replace("0.0%", "100.0%"), log.replace("5:8: info: reflekt REPORT", "5:9: info: reflekt REPORT"),
                    log.replace("risk=true", "risk=false"), log.replace("unsupported=1", "unsupported=0")):
            with self.assertRaises(ValueError):
                report(bad)

    def test_compile_errors_timeouts_missing_markers_and_tampered_logs(self):
        with TemporaryDirectory() as temp:
            path = Path(temp)
            log = path / "compiler.log"
            log.write_text("Reflekt mutation site 5\nerror: IR validation failed\n")
            receipt = dict(compile=1, application=None, timeout=None, logs={log.name:file_hash(log)})
            save(path / "receipt.json", receipt)
            self.assertEqual(read(path, "marked", 5)["status"], "compiler_error")
            self.assertEqual(read(path, "marked", 6)["status"], "harness_error")
            save(path / "receipt.json", dict(receipt, timeout="compile", compile=None))
            self.assertEqual(read(path, "marked", 5)["status"], "timed_out")
            log.write_text("Reflekt mutation site 5\n")
            with self.assertRaises(ValueError):
                read(path, "marked", 5)

    def test_derived_bytecode_or_trace_difference_alone_never_kills(self):
        control = dict(status="ok", samples={"access/false":"1|1|read", "access/true":"1|1|RECEIVER"}, java=[], coverage="consistent",
                       hits=[], trace="source", artifact="original")
        trial = dict(control, trace="different", artifact="different", hits=[5])
        self.assertEqual(classify(control, trial), {"status":"survived"})
        changed = dict(trial, samples={"access/false":"1|1|wrong", "access/true":"1|1|RECEIVER"})
        self.assertEqual(classify(control, changed), {"status":"repeat", "scenario":"access"})
        for repeated in (control, changed, dict(status="compiler_error"), dict(changed, hits=[], artifact="other")):
            self.assertEqual(classify(control, changed, repeated)["status"], "unstable")
        isolated = dict(name="access", control=control["samples"], mutated=changed["samples"])
        result = classify(control, changed, dict(changed, hits=[], isolated=isolated))
        self.assertEqual(result, dict(status="killed", witnesses={"access/false":["1|1|read", "1|1|wrong"]}))
        for failure in ("compiler_error", "application_error", "timed_out", "harness_error", "report_error"):
            self.assertEqual(classify(control, dict(status=failure))["status"], failure)


class IndependentWitnessTest(TestCase):
    def setUp(self):
        observations = {"class.companion/false": "7|1|true", "class.companion/true": "7|1|RECEIVER",
                        "other/false": "8|1|ok", "other/true": "8|1|RECEIVER"}
        self.control = dict(status="ok", samples=observations, java=[], coverage="consistent",
                            hits=[], trace="trace", artifact="original")

    def trial(self, value, unrelated=None):
        data = dict(self.control["samples"])
        data["class.companion/false"] = "7|1|" + value
        if unrelated:
            data["other/false"] = "8|1|" + unrelated
        return dict(self.control, samples=data, hits=[3], artifact="mutated")

    def confirm(self, trial):
        def pair(result):
            return {k:v for k,v in result["samples"].items() if k.startswith("class.companion/")}
        isolated = dict(name="class.companion", control=pair(self.control), mutated=pair(trial))
        return dict(trial, hits=[], isolated=isolated)

    def test_isolated_correct_value_change_is_independent_of_an_unrelated_failed_probe(self):
        trial = self.trial("false", "ERROR [java.util.NoSuchElementException]")
        decision = classify(self.control, trial, self.confirm(trial))
        self.assertEqual(decision["status"], "killed")
        self.assertEqual(decision["witnesses"], {"class.companion/false": ["7|1|true", "7|1|false"]})
        self.assertIn("other/false", decision["exceptions"])

    def test_exception_requires_the_same_named_pair_in_fresh_control_and_mutant_processes(self):
        trial = self.trial("ERROR [kotlin.jvm.KotlinReflectionNotSupportedError]")
        self.assertEqual(classify(self.control, trial)["scenario"], "class.companion")
        self.assertEqual(classify(self.control, trial, self.confirm(trial))["status"], "verified_exception")
        self.assertEqual(classify(self.control, trial, dict(trial, hits=[]))["status"], "unstable")
        for field in ("control", "mutated"):
            broken = self.confirm(trial)
            broken["isolated"][field]["class.companion/true"] = "7|1|wrong"
            self.assertEqual(classify(self.control, trial, broken)["status"], "unstable")

    def test_unrelated_or_infrastructure_exceptions_never_qualify(self):
        for kind in ("java.lang.LinkageError", "java.lang.NoClassDefFoundError", "java.lang.AssertionError",
                     "java.lang.OutOfMemoryError", "java.lang.NullPointerException", "java.lang.ClassCastException"):
            trial = self.trial("ERROR [" + kind + "]")
            with self.subTest(kind=kind):
                self.assertEqual(classify(self.control, trial)["status"], "application_error")


class MergeTest(TestCase):
    def test_requirements_round_up_without_losing_integer_precision(self):
        for size in (0, 1, 5, 20, 98, 119, 4421, 10**20 + 1):
            limits = requirements(size)
            for name, percent in (("minimum", 40), ("target", 85)):
                self.assertEqual(limits[name + "_percent"], percent)
                self.assertLess((limits[name] - 1) * 100, percent * size)
                self.assertGreaterEqual(limits[name] * 100, percent * size)
        for size, killed in ((0, 0), (False, 0), (-1, 0), (5.0, 2), (5, True), (5, 6), (5, -1), (5, 2.0)):
            with self.subTest(size=size, killed=killed), self.assertRaises(ValueError):
                assessment(size, killed, eligible=True, blocked=False)

    def test_gate_requires_a_complete_census(self):
        with self.assertRaises(ValueError):
            merge(dict(population="pilot"), None, 1, True)
        incomplete = dict(population="full", versions=list(VERSIONS), selected=["a"],
                          sites=[dict(scope="body", id=key) for key in ("a", "b")])
        for plan in (incomplete, dict(incomplete, selected=["a", "b"], versions=VERSIONS[:1])):
            with self.assertRaisesRegex(ValueError, "every paired"):
                merge(plan, None, 1, True)

    def test_kills_require_a_shared_named_witness_across_compilers(self):
        witness = dict(status="killed", witnesses={"call":["a", "b"]})
        self.assertEqual(combine({v:witness for v in VERSIONS}), "killed")
        with self.assertRaises(ValueError):
            combine({VERSIONS[0]:witness})
        for result in (dict(status="survived"), dict(status="uncovered"),
                       dict(status="killed", witnesses={"another":["a", "b"]})):
            self.assertEqual(combine(dict(zip(VERSIONS, [witness, result]))), "version_disagreement")

    def test_merging_requires_the_same_control_and_mutant_response(self):
        for outcome in ("killed", "verified_exception"):
            for other in (["a", "c"], ["x", "b"]):
                with self.subTest(outcome=outcome, other=other):
                    pair = dict(zip(VERSIONS, (dict(status=outcome, witnesses={"call": values})
                                               for values in (["a", "b"], other)), strict=True))
                    self.assertEqual(combine(pair), "version_disagreement")

    def test_matching_structured_public_reports_compare_by_value(self):
        pair = {v: dict(status="killed", witnesses={"REPORT.java": [[["getName", "reason"]], []]})
                for v in VERSIONS}
        self.assertEqual(combine(pair), "killed")
        pair[VERSIONS[-1]]["witnesses"]["REPORT.java"][1].append(["getName", "different reason"])
        self.assertEqual(combine(pair), "version_disagreement")

    def test_quota_includes_uncovered_timeouts_and_errors(self):
        rows = [dict(status=x) for x in ("killed", "uncovered", "timed_out", "compiler_error", "survived")]
        self.assertEqual(score(rows, 5)["denominator"], 5)
        self.assertEqual(score(rows, 5)["killed"], 1)
        with self.assertRaises(ValueError):
            score(rows, 6)

    def test_rejects_replaced_plan_mismatched_controls_and_duplicate_rows(self):
        plan = dict(selected=["a", "b", "c"], compiler="original", execution={"timeout": 90, "java": "JDK A"})
        parts = [dict(plan=digest(plan), controls="same", shards=2, index=i, execution=plan["execution"],
                      rows=[dict(id=k, status="uncovered", versions={v:dict(status="uncovered") for v in VERSIONS})
                            for k in selection(plan, i, 2).values()]) for i in range(2)]
        self.assertEqual([r["id"] for r in aggregate(plan, parts)], plan["selected"])
        with self.assertRaises(ValueError):
            aggregate(dict(plan, compiler="replacement"), parts)
        for key, value in (("index", 1), ("shards", 3), ("controls", "another"),
                           ("rows", parts[1]["rows"]), ("rows", parts[0]["rows"] * 2)):
            changed = copy.deepcopy(parts)
            changed[0][key] = value
            with self.assertRaises(ValueError):
                aggregate(plan, changed)
        parts[0]["rows"][0]["status"] = "killed"
        with self.assertRaises(ValueError):
            aggregate(plan, parts)
