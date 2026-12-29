from argparse import Namespace
import json
from pathlib import Path
import subprocess
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

import replay
from compiler_mutation.evidence import save
from fuzz.observations import compare
from optimization_matrix import PASSES, variants
from signature_testing import differences, main, matching_differences, transcripts
from signatures.experiment import evaluate, paired, split, summary, witness
from signatures.fixtures import recipes
from signatures.runner import compile_kotlin, extraction_skip, reference, transcript, verify_routes, TrialError
from compiler_mutation.plan import VERSIONS


class SignatureTesting(unittest.TestCase):
    def setUp(self):
        temporary = TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)

    def test_projection_fault_and_missing_output(self):
        ref = "observe\tp5\toutput\ts17:Array<OUT:String>\t\t\t\n"
        bad = ref.replace("OUT", "INVARIANT").replace("s17", "s23")
        actual = transcript(self.root, VERSIONS[0], bad, ref)
        difference, = compare(ref.splitlines(), actual)
        self.assertEqual((difference.key, difference.operation), ("p5", "output"))
        self.assertIn("INVARIANT", difference.actual)
        for output in ("", ref * 2, ref.replace("output", "input")):
            with self.assertRaisesRegex(ValueError, "Missing"):
                transcript(self.root, VERSIONS[0], output, ref)

    def test_extraction_rejects_an_internal_parent(self):
        self.assertIn("Java", extraction_skip(self.root))
        parent = self.root / "p5/Parent.kt"
        parent.parent.mkdir()
        parent.write_text("open class Parent<T> {\n}")
        self.assertIsNone(extraction_skip(self.root))
        relay = parent.with_name("Relay.java")
        relay.write_text("class Relay<U> extends Parent<U> {}")
        self.assertIn("public Java relay", extraction_skip(self.root))
        relay.write_text("public class Relay<U> extends Parent<U> {}")
        self.assertIsNone(extraction_skip(self.root))
        relay.write_text("public class Relay extends Parent<String> {}")
        self.assertIsNone(extraction_skip(self.root))
        parent.write_text("internal open class Parent<T> {\n}")
        self.assertIn("public", extraction_skip(self.root))

    def test_report_cannot_substitute_a_different_operation_for_invocation(self):
        (self.root / "Full1.kt").write_text('observe("p1", "invoke")')
        log = ("info: reflekt compilation report: calls=1 constants=0 direct=0 standard=0 "
               "indexed=1 fallback=0 unsupported=0 supportedCoverage=100.0%\n"
               "Full1.kt:1:1: info: reflekt decision 1 "
               "KOTLIN|kotlin.reflect.KClass|kotlin.reflect.KClass|GET|members|0||kotlin.collections.Collection|false "
               "Indexed risk=true\n"
               "Full1.kt:1:1: info: reflekt REPORT: members (indexed operation may require JVM fallback)")
        with self.assertRaisesRegex(ValueError, "Missing provider"):
            verify_routes(self.root, log, [])
        with self.assertRaisesRegex(ValueError, "Wrong inherited signature path"):
            verify_routes(self.root, log, ["generated.p1.ReflektIndex_test"])

    def test_reduced_marker_and_call_by_require_their_own_decisions(self):
        source = self.root / "Full1.kt"
        providers = ["generated.p1.ReflektIndex_test"]

        def trace(*operations):
            parts = [f"info: reflekt compilation report: calls={len(operations)} constants=0 direct=0 standard=0 "
                     f"indexed={len(operations)} fallback=0 unsupported=0 supportedCoverage=100.0%"]
            for n, op in enumerate(operations, 1):
                parts.append(f"Full1.kt:{n}:1: info: reflekt decision {n} "
                             f"KOTLIN|kotlin.reflect.KCallable|kotlin.reflect.KCallable|FUNCTION|{op}|0||*|false "
                             "Indexed risk=true")
                parts.append(f"Full1.kt:{n}:1: info: reflekt REPORT: {op} (indexed operation may require JVM fallback)")
            return "\n".join(parts)

        (self.root / "recipes.csv").touch()
        source.write_text('observe("p1", "input")')
        with self.assertRaisesRegex(ValueError, "Wrong inherited signature path"):
            verify_routes(self.root, trace("members", "parameters"), providers)
        verify_routes(self.root, trace("members", "parameters", "parameters"), providers)
        for observation, operation in (("named", "callBy"), ("marker", "hasAnnotation")):
            source.write_text(f'observe("p1", "{observation}")')
            with self.assertRaisesRegex(ValueError, "Wrong inherited signature path"):
                verify_routes(self.root, trace("members", "parameters", "parameters", "call"), providers)
            verify_routes(self.root, trace("members", "parameters", "parameters", operation), providers)
        source.write_text('observe("p1", "named")\nobserve("p1", "omitted")')
        lookups = ["members", "parameters", "parameters", "parameters"]
        with self.assertRaisesRegex(ValueError, "Wrong inherited signature path"):
            verify_routes(self.root, trace(*lookups, "callBy"), providers)
        verify_routes(self.root, trace(*lookups, "callBy", "callBy"), providers)

    def test_reference_requires_independent_invocation(self):
        for operation in ("invoke", "named", "omitted"):
            (self.root / "Full1.kt").write_text(f'observe("p1", "direct")\nobserve("p1", "{operation}")')
            ref = ("observe\tp1\tdirect\t1\t\tx=1,y=1\tx,y\n"
                   f"observe\tp1\t{operation}\t1\t\tx=1,y=1\tx,y\n")
            self.assertEqual(transcript(self.root, VERSIONS[0], ref), ref)
            for wrong in ("2\t\tx=1,y=1\tx,y", "1\t\ty=1,x=1\ty,x", "1\t\tx=2,y=1\tx,x,y"):
                with self.subTest(operation=operation, wrong=wrong), self.assertRaisesRegex(ValueError, "dispatch"):
                    transcript(self.root, VERSIONS[0], ref.splitlines()[0] + f"\nobserve\tp1\t{operation}\t{wrong}\n")

    def test_missing_required_argument_must_fail_before_dispatch(self):
        (self.root / "Full1.kt").write_text('observe("p1", "missingRequired")')
        ref = "observe\tp1\tmissingRequired\t[s0:,s8:rejected]\t\t\t\n"
        self.assertEqual(transcript(self.root, VERSIONS[0], ref), ref)
        for row in (ref.replace("rejected", "accepted"), ref.replace("s0:", "s6:parent")):
            with self.assertRaisesRegex(ValueError, "missing required"):
                transcript(self.root, VERSIONS[0], row)

    def test_only_rejected_source_is_a_generator_failure(self):
        source = self.root / "fixture"
        source.mkdir()
        (source / "Full1.kt").touch()
        cp = dict(compiler="compiler", full="full")

        def execute(command, log, timeout):
            log.write_text("test compiler output")
            if "timeout" in log.parts:
                raise subprocess.TimeoutExpired(command, timeout)
            return 1

        with patch("signatures.runner.execute", side_effect=execute):
            for name in ("timeout", "rejection"):
                with self.assertRaises(TrialError):
                    reference(source, self.root / name, VERSIONS[0], cp)
        self.assertTrue((self.root / "timeout/reference-failure.json").is_file())
        self.assertFalse((self.root / "timeout/generator-failure.json").exists())
        self.assertTrue((self.root / "rejection/generator-failure.json").is_file())

    def test_java_relay_is_resolved_by_k2_then_checked_against_the_kotlin_classes(self):
        source = self.root / "fixture"
        parent = source / "p1/Parent.kt"
        parent.parent.mkdir(parents=True)
        relay = parent.with_name("Relay.java")
        for file in (parent, relay, source / "Full1.kt"):
            file.touch()
        calls = []

        def execute(command, log, timeout):
            calls.append(command)
            log.write_text("test compiler output")
            return int(command[0] == "javac")

        out = self.root / "relay"
        with patch("signatures.runner.execute", side_effect=execute):
            with self.assertRaisesRegex(TrialError, "javac failed"):
                reference(source, out, VERSIONS[0], dict(compiler="compiler", full="full"))
        k2, javac = calls
        self.assertIn(parent, k2)
        self.assertIn(relay, k2)
        self.assertIn(relay, javac)
        self.assertIn(str(out / "full/classes"), javac[javac.index("-cp") + 1])
        self.assertTrue((out / "generator-failure.json").is_file())

    def test_reduction_preserves_both_compilers_and_the_pass_mode(self):
        ref = "observe\tp5\tinput\tfalse\t\t\t\n"
        changed = ref.replace("false", "true")
        pair = {(v, "enabled"): (ref, changed) for v in VERSIONS}
        target = differences(pair)[0]
        single = dict(pair)
        single[VERSIONS[1], "enabled"] = ref, ref
        single[VERSIONS[1], "disabled"] = ref, changed
        self.assertNotEqual(matching_differences(pair, target), matching_differences(single, target))
        self.assertNotEqual(transcripts(pair, "enabled"), transcripts(single, "enabled"))
        different = dict(pair)
        different[VERSIONS[1], "enabled"] = ref, changed.replace("true", "null")
        self.assertNotEqual(matching_differences(pair, target), matching_differences(different, target))

    def test_compiler_receipt_records_each_pass_exclusion_and_an_unmodified_reference(self):
        cp = dict(compiler="k2.jar", full="kotlin-reflect.jar", runtime="reflekt-runtime.jar")
        prefix = "plugin:io.heapy.reflekt:disabledOptimizations="
        disabled = {"enabled": [], "disabled": sorted(PASSES), **{f"without_{p}": [p] for p in PASSES}}
        self.assertEqual(set(variants()), set(disabled))

        def execute(command, log, timeout):
            log.write_text("")
            return 0

        with patch("signatures.runner.execute", side_effect=execute):
            for mode in ["full", *disabled]:
                folder = self.root / mode
                folder.mkdir()
                plugin = None if mode == "full" else "plugin.jar"
                compile_kotlin(folder, cp, ["Full0.kt"], plugin, [], mode, folder / "classes")
                args = json.loads((folder / "compiler.json").read_text())["command"]
                flags = [arg for arg in args if arg.startswith(prefix)]
                if mode == "full":
                    self.assertFalse(any(arg.startswith(("-Xplugin=", "plugin:io.heapy.reflekt:")) for arg in args))
                    self.assertEqual(args[args.index("-classpath") + 1], cp["full"])
                else:
                    self.assertIn("-Xplugin=plugin.jar", args)
                    self.assertEqual(flags, [prefix + "|".join(disabled[mode])] if disabled[mode] else [])

    def test_unsupported_or_empty_recipes_are_rejected(self):
        file = self.root / "recipes.csv"
        for text in ("# signatures,7,0\nheader\n0,true\n", "# signatures,6,0\nheader\n"):
            file.write_text(text)
            with self.assertRaisesRegex(ValueError, "Unknown or empty"):
                recipes(self.root)

    def test_selects_independent_changes_at_the_same_site(self):
        corpus = self.root / "training"
        fixture = corpus / "fixture"
        fixture.mkdir(parents=True)
        first = dict(key="p1", operation="input")
        second = dict(key="p4", operation="bounds")
        save(self.root / "inventory.json", dict(seed=61, evaluation_seed=62, train=["a"], test=["b"]))
        save(self.root / "frozen.json", dict(training=replay.digest(fixture)))
        save(corpus / "results.json", dict(a=dict(status="value_change", changes=[first, second])))
        args = Namespace(corpus=corpus, replay_site=None, reduce_site="a", observation=None)
        self.assertEqual(witness(args)[3:], (first, 61))
        args.observation = "p4.bounds"
        self.assertEqual(witness(args)[3:], (second, 61))
        args.observation = "p1.output"
        with self.assertRaisesRegex(ValueError, "Unknown observation"):
            witness(args)
        args.reduce_site = "b"
        with self.assertRaisesRegex(ValueError, "split"):
            witness(args)
        args.reduce_site = "a"
        (fixture / "Full1.kt").touch()
        with self.assertRaisesRegex(ValueError, "Frozen"):
            witness(args)

    def test_site_replay_uses_the_confirmed_sources_without_a_generator(self):
        fixture = self.root / "confirmation/fixture"
        fixture.mkdir(parents=True)
        target = dict(key="p1", operation="input")
        saved = dict(site="a", target=target, seed=61, stable=True, sha256=replay.digest(fixture))
        save(self.root / "reduction.json", saved)
        args = Namespace(replay_site=self.root)
        self.assertEqual(witness(args), (saved, fixture.resolve(), "a", target, 61))
        (fixture / "Full1.kt").touch()
        with self.assertRaisesRegex(ValueError, "changed mutation"):
            witness(args)

    def test_targeted_batch_needs_no_training_split_or_claim_of_novelty(self):
        batch = self.root / "batch"
        fixture = batch / "fixture"
        fixture.mkdir(parents=True)
        change = dict(key="p2", operation="input")
        save(self.root / "inventory.json", dict(seed=44, batch=["hit", "miss"]))
        save(self.root / "frozen.json", dict(batch=replay.digest(fixture)))
        rows = dict(hit=dict(status="value_change", changes=[change]), miss=dict(status="survived"))
        save(batch / "results.json", rows)
        args = Namespace(corpus=batch, replay_site=None, reduce_site="hit", observation=None)
        self.assertEqual(witness(args)[3:], (change, 44))
        args.reduce_site = "miss"
        with self.assertRaisesRegex(ValueError, "confirmed value change"):
            witness(args)
        report = summary(None, rows, dict(compilation_seconds=3), 2)
        self.assertEqual(report["detected"], ["hit"])
        self.assertNotIn("new", report)
        self.assertFalse(report["within_budget"])

    def test_malformed_exception_and_counts_are_never_observations(self):
        ref = "observe\tp1\tinvoke\t1\t\ttag=1\ttag\n"
        for row in (ref.replace("\t1\t", "\t-\t"), ref.replace("tag=1", "tag=2"),
                    ref.replace("\t1\t\t", "\t1\tjava.lang.Error\t")):
            with self.assertRaisesRegex(ValueError, "Malformed"):
                transcript(self.root, VERSIONS[0], row, ref)

    def test_held_out_sites_do_not_drive_selection(self):
        statuses = dict(a="survived", b="survived", c="value_change", d="value_change",
                        e="uncovered", f="compiler_error")
        rows = {v: {k: dict(status=s) for k, s in statuses.items()} for v in VERSIONS}
        groups, train, test = split(rows, statuses)
        self.assertEqual(groups["f"], "inconclusive")
        self.assertEqual(set(train), {"a", "c", "e"})
        self.assertEqual(set(test), {"b", "d"})
        rows[VERSIONS[0]]["a"] = dict(status="value_change")
        self.assertEqual(paired({v: rows[v]["a"] for v in VERSIONS}), "inconclusive")

    def test_one_sided_control_difference_is_replayable_before_any_mutant(self):
        output = self.root / "experiment"
        fixture = output / "current/fixture"
        jar = self.root / "compiler.jar"
        jar.touch()
        ref = "observe\tp0\tinput\tfalse\t\t\t\n"
        changed = ref.replace("false", "true")
        pair = {(v, "enabled"): (ref, changed if v == VERSIONS[0] else ref) for v in VERSIONS}

        def campaign(args, cp, compiler, jar, root):
            fixture.mkdir(parents=True)
            (fixture / "Full0.kt").write_text('observe("p0", "input")')
            return evaluate(fixture, fixture.parent, cp, jar, None, {}, 60, args.seed + 1)

        def observe(src, folder, version, cp, libraries, plugin, reference):
            self.assertEqual(folder.name, "control")
            return dict(values={"application": pair[version, "enabled"][1]}, hits={"consumer": []})

        argv = ["driver", "--audit", "fixed", "--seed", "8", "--jar", str(jar), "--out", str(output)]
        with (patch("sys.argv", argv), patch("signature_testing.inputs", return_value=(dict.fromkeys(VERSIONS, {}), None)),
              patch("signatures.experiment.campaign", side_effect=campaign),
              patch("signatures.experiment.reference", return_value=([], ref)),
              patch("signatures.experiment.observe", side_effect=observe),
              patch("signature_testing.check", return_value=pair),
              patch("signature_testing.candidates", side_effect=AssertionError("Unexpected Kotlin reducer"))):
            self.assertEqual(main(), 1)
        failure = fixture.parent / "failures/source/1/reduced/manifest.json"
        data = replay.read_failure(failure, "integration/signature_testing.py")
        self.assertEqual(data["seed"], 9)
        self.assertEqual(data["layout"]["transcripts"], transcripts(pair, "enabled"))
        self.assertFalse((fixture.parent / "results.json").exists())

    def test_coverage_retains_unsampled_sites_and_requires_a_working_control(self):
        coverage = {VERSIONS[0]: [0, 1], VERSIONS[1]: [1, 2]}

        def observe(src, folder, version, cp, libraries, plugin, reference):
            hits = coverage[version] if folder.name == "coverage" else []
            return dict(values={"application": reference}, hits={"consumer": hits})

        payload = Namespace(write=lambda version, target: target.touch())
        args = (self.root, self.root, dict.fromkeys(VERSIONS), "control", payload, {"a": (0, "Owner")}, 60, 42)
        with patch("signatures.experiment.reference", return_value=([], "ok")), \
                patch("signatures.experiment.observe", side_effect=observe):
            rows, hits = evaluate(*args)
            self.assertEqual(rows["a"]["status"], "uncovered")
            self.assertEqual(hits, coverage)
            coverage[VERSIONS[1]] = []
            with self.assertRaisesRegex(TrialError, "Instrumented control"):
                evaluate(*args)

    def test_timeouts_and_lost_sites_are_distinct(self):
        baseline = dict(a="survived", b="value_change", c="value_change", d="uncovered")
        rows = {k: dict(status=s, reached={v: True for v in VERSIONS})
                for k, s in dict(a="value_change", b="budget", c="survived", d="survived").items()}
        report = summary(baseline, rows, dict(compilation_cpu=4, compilation_seconds=3), 2)
        self.assertFalse(report["within_budget"])
        self.assertEqual(report["unresolved"], ["b"])
        self.assertEqual(report["newly_reached"], ["d"])
        self.assertEqual(report["new"], ["a"])
        self.assertEqual(report["lost"], ["c"])
