from base64 import b64encode
import copy
from unittest import TestCase
from component_oracles import evidence as e
from component_oracles import specification as spec


def wire(value):
    return b64encode(value.encode()).decode()


class Protocol(TestCase):
    def setUp(self):
        self.body = "loaded\t" + wire("ok") + "\noper\t" + wire("0") + "\n"
        self.err = "Reflekt mutation site 5\n"

    def read(self, body=None, err=None, status=0):
        return e.read(self.body if body is None else body, self.err if err is None else err,
                      status, {"oper": 1}, "ok", 10)

    def test_bad_output(self):
        for body in ("", "noise\n", self.body * 2, self.body.replace("oper", "other"),
                     self.body.replace("MA==", "***"), self.body.replace(wire("ok"), wire("mutant"))):
            with self.subTest(body=body):
                with self.assertRaises(ValueError):
                    self.read(body)

    def test_wrong_stderr(self):
        for err in (self.err * 2, self.err.replace("5", "10"), "garbage\n", self.err + "error\n"):
            with self.assertRaises(ValueError):
                self.read(err=err)

    def test_nonzero(self):
        self.assertEqual(self.read(status=1)["status"], "process_error")
        self.assertEqual(self.read(status="timeout")["status"], "timeout")

    def test_complete_value(self):
        self.assertEqual(self.read(), dict(status="ok", values={"oper": 0}, markers=[5]))


class Paired(TestCase):
    def setUp(self):
        self.rows = {v: {name: dict(status="ok", values=dict(oper=0), markers=[5] if name == "marked" else [])
                         for name in e.MUTANTS} for v in e.VERSIONS}

    def status(self, rows=None, coverage=True):
        return e.classify(rows or self.rows, 5, {"oper": 1}, coverage)["status"]

    def test_confirmed(self):
        self.assertEqual(self.status(), "phase_difference")

    def test_no_credit_for_same_value(self):
        result = e.classify(self.rows, 5, {"oper": 0}, True)
        self.assertEqual(result["status"], "unchanged")

    def test_no_coverage(self):
        self.assertEqual(self.status(coverage=False), "not_observed")

    def test_incomplete(self):
        for edit in ("version", *e.MUTANTS):
            rows = copy.deepcopy(self.rows)
            if edit == "version":
                del rows[e.VERSIONS[0]]
            else:
                del rows[e.VERSIONS[1]][edit]
            with self.assertRaises(ValueError):
                self.status(rows)

    def test_wrong_marker(self):
        for label in e.MUTANTS:
            for markers in ([4], [4, 5], [] if label == "marked" else [5]):
                rows = copy.deepcopy(self.rows)
                rows[e.VERSIONS[1]][label]["markers"] = markers
                self.assertEqual(self.status(rows), "wrong_marker")

    def test_process_failures(self):
        for label in e.MUTANTS:
            for state in ("timeout", "process_error", "harness_error"):
                rows = copy.deepcopy(self.rows)
                rows[e.VERSIONS[0]][label]["status"] = state
                self.assertEqual(self.status(rows), "failed_trial")

    def test_instrumentation(self):
        self.rows[e.VERSIONS[0]]["marked"]["values"]["oper"] = 2
        self.assertEqual(self.status(), "marker_sensitive")

    def test_repeat(self):
        self.rows[e.VERSIONS[1]]["repeat"]["values"]["oper"] = 1
        self.assertEqual(self.status(), "unstable")

    def test_disagree(self):
        for trial in self.rows[e.VERSIONS[1]].values():
            trial["values"]["oper"] = 2
        self.assertEqual(self.status(), "different_by_version")

    def test_type_confusion(self):
        for row in self.rows.values():
            for trial in row.values():
                trial["values"]["oper"] = False
        with self.assertRaises(ValueError):
            self.status()

class Routing(TestCase):
    def setUp(self):
        def site(key, source, method, scope="body"):
            path = "compiler/src/commonMain/kotlin/io/heapy/reflekt/" + source + ".kt"
            return dict(id=key, owner=source+"Kt", method=method, descriptor="()I", scope=scope,
                        operation="int-return", targets={v: {"path": path} for v in e.VERSIONS})
        rows = [site("a", "model/ClassEmission", "getStored"),
                site("b", "plugin/generation/MetadataBatches", "batchEnd"),
                site("c", "plugin/analysis/DefaultArguments", "analyzeDefaults"),
                site("d", "plugin/optimization/MemberLookupFusion", "named"),
                site("e", "plugin/generation/MetadataBatches", "unsupported"),
                site("f", "plugin/generation/MetadataBatches", "batchEnd", "synthetic")]
        self.plan = dict(sites=rows, selected=list("abcde"), population="full", versions=list(e.VERSIONS))

    def test_select_whole_methods_or_exact_drawn_sites(self):
        self.assertEqual(list(spec.select(self.plan, ["emission", "batch"])), ["a", "b"])
        rows = spec.select(self.plan, ids=["c", "a"])
        self.assertEqual(list(rows), ["a", "c"])
        self.assertEqual(rows["c"]["slot"], 2)
        self.assertEqual(rows["c"]["profile"], "defaults")

    def test_lookup_positive_preserves_the_primary_negative_examples(self):
        for other in (["d", "a"], ["b"]):
            with self.assertRaises(ValueError):
                spec.select(self.plan, ids=other, positive=True)
        self.assertEqual(list(spec.select(self.plan, ids=["d"], positive=True)), ["d"])
        self.assertEqual(set(spec.lookup(True)), {"lookupName", "lookupReverse", "lookupConstructor"})
        self.assertIn("lookupDynamic", spec.ANSWERS["lookup"])
        self.assertIn("lookupDynamic", spec.program("lookup"))
        self.assertNotIn("lookupDynamic", spec.program("lookup", True))

    def test_unknown_or_duplicate_sites_cannot_be_substituted(self):
        for ids in (["f"], ["a", "a"], ["e"], ["x"]):
            with self.assertRaises(ValueError):
                spec.select(self.plan, ids=ids)
        for profiles in (["bad"], ["inline"], ["batch", "empty"], ["defaults", "defaults"]):
            with self.assertRaises(ValueError):
                spec.select(self.plan, profiles)
        with self.assertRaises(ValueError):
            spec.select(self.plan, ["emission"], ["c"])

    def test_renamed_source_or_inconsistent_control_fails(self):
        self.plan["sites"][0]["targets"][e.VERSIONS[0]]["path"] = "missing/ClassEmission.kt"
        with self.assertRaises(ValueError):
            spec.select(self.plan, ["emission"])
        self.plan["selected"].pop()
        with self.assertRaises(ValueError):
            spec.select(self.plan, ["batch"])


class ContractAnswers(TestCase):
    def test_all_standard_class_operations_have_three_independent_answers(self):
        result = spec.ANSWERS["emission"]
        self.assertEqual(len(result), 3 * 39)
        self.assertTrue(result["members.DECLARED_MEMBER_EXTENSION_PROPERTIES"])
        self.assertFalse(result["stored.DECLARED_MEMBER_EXTENSION_PROPERTIES"])
        self.assertTrue(result["stored.COMPANION_OBJECT"])
        self.assertFalse(result["members.CREATE_INSTANCE"])

    def test_full_and_empty_inputs_stay_separate(self):
        self.assertEqual(spec.ANSWERS["batch"]["generic.oversized"], 1)
        self.assertEqual(spec.ANSWERS["empty"]["generic.empty"], 0)
        self.assertIn("slots.0", spec.ANSWERS["empty"])
        self.assertNotIn("slots.0", spec.ANSWERS["signature"])
        self.assertIn("%7C", spec.ANSWERS["key"]["key.2"])
        self.assertIn("Δ", spec.ANSWERS["key"]["key.6"])

class Results(TestCase):
    def setUp(self):
        self.rows = {"a": dict(profile="batch", evidence="inline_template"),
                     "b": dict(profile="batch", evidence="ir_factory"),
                     "c": dict(profile="scope", evidence="k2_ir")}
        self.manifest = dict(selection=self.rows, purpose="compiler-components-no-score")
        self.records = {
            "batch": dict(sites={"a": dict(status="phase_difference"), "b": dict(status="unchanged")}),
            "scope": dict(sites={"c": dict(status="not_observed")}),
        }

    def test_components_never_produce_a_release_score(self):
        from compiler_components import report
        summary = report(self.manifest, self.records, "digest")
        self.assertNotIn("score", summary)
        self.assertNotIn("outcomes", summary)
        self.assertEqual(summary["evidence"], {
            "inline_template": {"phase_difference": 1}, "ir_factory": {"unchanged": 1},
            "k2_ir": {"not_observed": 1},
        })

    def test_missing_repeated_or_misplaced_sites(self):
        from compiler_components import report
        for change in (None, "a", "c"):
            records = copy.deepcopy(self.records)
            if change is None:
                del records["batch"]["sites"]["b"]
            else:
                records["scope"]["sites"]["a"] = records["batch"]["sites"]["a"]
                if change == "c":
                    del records["batch"]["sites"]["a"]
            with self.assertRaises(ValueError):
                report(self.manifest, records, "digest")

    def test_host_or_verifier_failure_stays_visible(self):
        from compiler_components import report
        trial = self.records["batch"]["sites"]["a"]
        for reason in ("timeout", "harness_error", "unexpected_backend_change"):
            trial.update(status="failed_trial", trials={e.VERSIONS[0]: {"marked": dict(status=reason)}})
            summary = report(self.manifest, self.records, "digest")
            self.assertEqual(summary["blocked"], {"a": [reason]})
            self.assertEqual(summary["evidence"]["inline_template"], {"failed_trial": 1})

    def test_a_missing_marker_is_not_a_valid_failure_for_the_requested_mutation(self):
        from pathlib import Path
        from tempfile import TemporaryDirectory
        from component_oracles.process import execute, read
        import sys
        with TemporaryDirectory() as work:
            folder = Path(work) / "trial"
            execute(folder, [sys.executable, "-c", "raise SystemExit(1)"], "base", 10)
            status = read(folder, "base", dict(profile="key", slot=0), "marked", 1)
            self.assertEqual(status["status"], "harness_error")
            (folder / "stderr.log").write_text("Reflekt mutation site 0\n")
            with self.assertRaises(ValueError):
                read(folder, "base", dict(profile="key", slot=0), "marked", 1)

class IndependentBytecode(TestCase):
    def test_only_accepted_descriptors_must_exist_on_their_real_owners(self):
        names = spec.descriptors()
        self.assertIn("contract/Descriptor.<init>()V", names)
        self.assertIn("contract/Descriptor.isReady()Z", names)
        self.assertIn("contract/Descriptor.share(Ljava/lang/Object;)Ljava/lang/Object;", names)
        self.assertIn("contract/peer/External.getValue()I", names)
        self.assertIn("contract/Reads.getIndex()I", names)
        self.assertFalse(any(value.endswith("null") for value in names))
        spec.check_descriptors(names | {"contract/Other.some()V"})
        with self.assertRaises(ValueError):
            spec.check_descriptors({row.replace("getIndex()I", "getIndex()J") for row in names})
        with self.assertRaises(ValueError):
            spec.check_descriptors({row.replace("contract/Reads.", "contract/Other.") for row in names})

    def test_inline_generic_batch_template_cannot_look_like_a_live_call(self):
        direct = dict(method="batchEnd", descriptor="(Ljava/util/List;II)I")
        template = dict(method="batchEnd", descriptor="(Ljava/util/List;IILkotlin/jvm/functions/Function1;)I")
        self.assertEqual(spec.evidence_kind(direct, "batch"), "ir_factory")
        self.assertEqual(spec.evidence_kind(template, "batch"), "inline_template")
        self.assertEqual(spec.evidence_kind(template, "empty"), "inline_template")
        self.assertEqual(spec.evidence_kind({}, "lookup"), "k2_ir")

class Baseline(TestCase):
    def setUp(self):
        self.rows = {role: dict(status="ok", values={"a": True}, markers=[7] if role == "coverage" else [])
                     for role in e.CONTROLS}

    def test_exact_independent_control_before_and_after(self):
        self.assertEqual(e.baseline(self.rows, {"a": True}), {7})
        for role in e.CONTROLS:
            altered = copy.deepcopy(self.rows)
            altered[role]["values"]["a"] = False
            with self.assertRaises(ValueError):
                e.baseline(altered, {"a": True})
        with self.assertRaises(ValueError):
            e.baseline(self.rows, {"a": False})

    def test_no_markers_allowed_on_plain_controls(self):
        self.rows["restored"]["markers"] = [7]
        with self.assertRaises(ValueError):
            e.baseline(self.rows, {"a": True})

    def test_false_is_not_zero_and_true_is_not_success(self):
        with self.assertRaises(ValueError):
            e.read("", "", False, {}, "hash", 0)
        self.rows["control"]["values"]["a"] = 1
        with self.assertRaises(ValueError):
            e.baseline(self.rows, {"a": True})


class PreviousOutput(TestCase):
    def test_only_scope_adds_the_current_compilation_output_to_the_probe_classpath(self):
        import os
        from pathlib import Path
        from component_oracles.process import command

        work = Path("work")
        for profile in ("shared", "scope"):
            row = dict(profile=profile, owner="owner")
            cp = dict(compiler="K2.jar", full="full.jar")
            folder = Path("trial")
            args, _ = command(work, e.VERSIONS[0], cp, row, "backend", folder)
            paths = args[args.index("-classpath") + 1].split(os.pathsep)
            self.assertEqual(paths, ["full.jar", str(folder / "classes")] if profile == "scope" else ["full.jar"])

    def test_each_role_gets_an_independent_copy_of_the_unmodified_previous_output(self):
        from pathlib import Path
        from tempfile import TemporaryDirectory
        import sys
        from zipfile import ZipFile
        from component_oracles.process import execute

        with TemporaryDirectory() as work:
            seed = Path(work) / "before"
            seed.mkdir()
            (seed / "prior.class").write_bytes(b"before")
            for role in ("control", "mutated"):
                folder = Path(work) / role
                target = folder / "classes/prior.class"
                execute(folder, [sys.executable, "-c",
                                 "import sys;open(sys.argv[1],'ab').write(sys.argv[2].encode())", str(target), role],
                        "owner", 10, seed)
                with ZipFile(folder / "classes.zip") as archive:
                    self.assertEqual(archive.read("prior.class"), b"before" + role.encode())
            self.assertEqual((seed / "prior.class").read_bytes(), b"before")


class KnownCompanions(TestCase):
    def test_only_announced_companion_queries_use_the_additional_input(self):
        positive = spec.answers("scope", True)
        ordinary = spec.answers("scope", False)
        self.assertIn("companion.Plain", ordinary)
        self.assertNotIn("companion.Plain", positive)
        self.assertEqual(positive["companion.PrivateFacade"], "UNINDEXED")
        self.assertEqual(positive["companion.Facade"], "FILE")
        self.assertEqual(positive["filtered.companion"], "UNINDEXED")
        self.assertEqual(positive["origin.Plain"], ordinary["origin.Plain"])
        with self.assertRaises(ValueError):
            spec.answers("compact", True)
