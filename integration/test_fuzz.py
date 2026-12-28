from dataclasses import replace
import json
import subprocess
from unittest.mock import patch

from replay import arguments
from fuzz import runner
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest import TestCase

from fuzz.build import BuildError, KOTLIN, LITE, classpath, variants
from fuzz.observations import Difference, compare, expected
from fuzz.programs import FIXED, HERE, Fixture, render
from fuzz.reducer import minimize
from fuzz.runner import batches
from generate import FAMILIES, WIDTHS, matrix, seeded


class Scratch(TestCase):
    def setUp(self):
        temp = TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)


class ResultCoverageTest(Scratch):
    @patch.object(runner, "consumer_help")
    def test_check_cannot_succeed_with_a_missing_or_repeated_surface_or_mode(self, preflight):
        (self.root / "build").mkdir()
        modes = ["enabled", "disabled"]
        results = [runner.Result(api, mode, "ok", "ok", [], [])
                   for api in ("full", "lite") for mode in modes]
        for rows in ([], results[:2], results[:3], results + [results[0]], results[:3] + [results[0]]):
            with self.subTest(rows=rows), patch.object(runner, "ROOT", self.root), \
                    patch.object(runner, "evaluate", return_value=rows), \
                    self.assertRaisesRegex(ValueError, "Missing|Unexpected"):
                runner.check(731, "2.5.0", modes, [range(1)])
        with patch.object(runner, "ROOT", self.root), patch.object(runner, "evaluate", return_value=results):
            self.assertEqual(0, runner.check(731, "2.5.0", modes, [range(1)]))
        self.assertIn("compiler=2.5.0", preflight.call_args.args[2])


class GeneratorTest(Scratch):
    def test_existing_matrix_and_version_specific_contexts(self):
        (self.root / "context-references").mkdir()
        (self.root / "context-references/Captured.kt").write_text("captured")
        folder = self.root / "scenarios"
        folder.mkdir()
        for version in KOTLIN:
            matrix(self.root, version)
            source = (folder / "Generated.kt").read_text()
            self.assertEqual(24, source.count("class Sample"))
            self.assertEqual(24, source.count("exercise(Sample"))
            self.assertEqual(version == "2.5.0", "compareCaptured()" in source)
            self.assertEqual(version == "2.5.0", (folder / "Captured.kt").exists())

    def test_thousands_of_inputs_are_independent_of_batch_size_and_shard_order(self):
        expected_programs = [seeded(71, i) for i in range(2048)]
        selected = [*range(8, 16), *range(8)]
        together = [seeded(71, i) for chunk in batches(2048, 16, selected, 37) for i in chunk]
        self.assertEqual(expected_programs, together)
        self.assertNotEqual(seeded(72, 0), together[0])
        self.assertEqual(set(FAMILIES), {p.family for p in together})
        self.assertEqual(set(WIDTHS), {len(p.arguments) for p in together if p.family == "defaults"})
        self.assertEqual(set(range(1, 11)), {p.depth for p in together if p.family == "hierarchy"})
        self.assertEqual({"private", "protected", "internal"}, {p.visibility for p in together if p.family == "access"})
        self.assertTrue(all(set(p.supplied) <= set(p.arguments) for p in together))
        for index in (0, 3, 5, 65, 171, 987, 1000):
            program = together[index]
            render(Fixture((program,)), self.root / "one")
            render(Fixture(tuple(together[index:index + 3])), self.root / "many")
            for surface in ("Lite", "Full"):
                file = f"{surface}{index}.kt"
                self.assertEqual((self.root / "one" / file).read_bytes(), (self.root / "many" / file).read_bytes())

    def test_generated_arguments_preserve_user_evaluation_order_across_default_masks(self):
        wide = replace(seeded(731, 15), supplied=(32, 0, 31))
        render(Fixture((wide,)), self.root)
        for surface in ("Full", "Lite"):
            text = (self.root / f"{surface}15.kt").read_text()
            positions = [text.index(f'put(fn.parameters[{n + 1}], step("arg{n}"') for n in wide.supplied]
            self.assertEqual(sorted(positions), positions)

    def test_uneven_shards_are_disjoint_and_reject_duplicates(self):
        ids = [i for shard in range(7) for batch in batches(53, 7, [shard], 3) for i in batch]
        self.assertEqual(list(range(53)), ids)
        for args in [(0, 1, [], 1), (2, 0, [], 1), (2, 3, [], 1), (2, 2, [-1], 1),
                     (2, 2, [2], 1), (2, 2, [0, 0], 1), (2, 2, [], 0)]:
            with self.assertRaises(ValueError):
                list(batches(*args))

    def test_one_disabled_configuration_per_optimizer_pass(self):
        modes = variants()
        names = modes["enabled"]
        self.assertTrue(names)
        self.assertEqual([], modes["disabled"])
        self.assertEqual(len(names) + 2, len(modes))
        for name in names:
            self.assertEqual([n for n in names if n != name], modes["without_" + name])


class ReductionTest(Scratch):
    def test_bad_candidates_are_replayable_and_do_not_discard_progress(self):
        programs = tuple(seeded(32, i) for i in range(5))
        case = Fixture(programs)
        mismatch = Difference("p1", "nested", "expected", "actual")
        initial = runner.Result("full", "enabled", "expected", "actual", [mismatch], [])
        runner.write_sources(self.root, case)
        out = self.root / "failure"
        faults = [RuntimeError("VerifyError"), ValueError("oracle"),
                  subprocess.CalledProcessError(2, ["java"]), subprocess.TimeoutExpired(["java"], 1)]
        pending = iter([None, *faults])

        def evaluate(*_):
            error = next(pending, None)
            if error is not None:
                raise error
            yield initial

        with patch.object(runner, "failure_folder", return_value=out), patch.object(runner, "evaluate", evaluate):
            runner.reduce_failure(self.root, case, 32, "2.5.0", initial)
        rejected = sorted(out.glob("rejected/*/manifest.json"))
        self.assertEqual(len(faults), len(rejected))
        for error, path in zip(faults, rejected):
            self.assertEqual(arguments(path)[1], "integration/fuzz.py")
            self.assertIn(str(error), (path.parent / "actual.txt").read_text())
            self.assertEqual("execution", json.loads(path.read_text())["edits"][0]["kind"])
        for path in (out / "original/manifest.json", out / "manifest.json"):
            self.assertEqual(arguments(path)[1], "integration/fuzz.py")
        self.assertGreater(len(json.loads((out / "manifest.json").read_text())["edits"]), 1)

    def test_unstable_original_or_reduced_target_cannot_be_published_as_a_reproducer(self):
        program = replace(seeded(731, 1), features=(), nesting=0, nullable=False)
        case = Fixture((program,), focus=("full", program.key, "nested"))
        target = Difference(program.key, "nested", "expected", "different")
        failure = runner.Result("full", "enabled", "expected", "different", [target], [])
        changed = replace(failure, actual="changed", mismatches=[replace(target, actual="changed")])
        for i, sequence in enumerate(([changed], [failure, changed])):
            runner.write_sources(self.root, case)
            out = self.root / str(i)
            with patch.object(runner, "failure_folder", return_value=out), \
                    patch.object(runner, "evaluate", side_effect=[iter([item]) for item in sequence]), \
                    self.assertRaisesRegex(RuntimeError, "Unstable"):
                runner.reduce_failure(self.root, case, 731, KOTLIN[0], failure)
            self.assertTrue((out / "original/manifest.json").is_file())
            self.assertFalse((out / "manifest.json").exists())

    def test_drop_declarations_arguments_and_calls_but_preserve_the_exact_witness(self):
        wide = replace(seeded(731, 15), supplied=(0, 2, 30, 31, 32), features=("vararg", "secondary"))
        case = Fixture((seeded(731, 0), wide, seeded(731, 16)), tuple(FIXED))
        render(case, self.root / "original")
        self.assertIn("class Numbers", (self.root / "original/Full15.kt").read_text())
        mismatch = Difference(wide.key, "mixed", fold(wide), fold(wide, 31))
        rejected = []

        def trial(candidate):
            current = next(p for p in candidate.programs if p.key == wide.key)
            self.assertLessEqual(set(current.supplied), set(current.arguments))
            if not current.arguments:
                rejected.append(current)
                raise BuildError("invalid input")
            return compare([fold(current)], fold(current, 31))

        reduced, edits, reduced_target = minimize(case, "full", mismatch, trial)
        self.assertEqual([reduced_target], trial(reduced))
        self.assertTrue(rejected)
        self.assertTrue(edits)
        self.assertEqual((), reduced.fixed)
        self.assertEqual((replace(wide, arguments=(31,), supplied=(31,), features=(), nullable=False),), reduced.programs)
        render(reduced, self.root)
        text = (self.root / "Full15.kt").read_text()
        self.assertIn("fun fold(p31: Int", text)
        self.assertIn("put(fn.parameters[1]", text)
        self.assertNotIn("class Numbers", text)
        self.assertEqual(1, text.count("observe("))
        self.assertEqual([], list(self.root.glob("Lite*.kt")))

    def test_cannot_remove_a_necessary_second_program_or_change_the_operation(self):
        case = Fixture(tuple(seeded(32, i) for i in range(9)))
        mismatch = Difference("p1", "nested", "expected", "actual")

        def trial(candidate):
            if all(p.key != "p6" for p in candidate.programs):
                return [replace(mismatch, operation="stars")]
            return [mismatch]

        reduced, _, reduced_target = minimize(case, "full", mismatch, trial)
        self.assertEqual(mismatch, reduced_target)
        types, hierarchy = reduced.programs
        self.assertEqual(("p1", "p6"), (types.key, hierarchy.key))
        self.assertEqual((0, (), False), (types.nesting, types.features, types.nullable))
        self.assertEqual(1, hierarchy.depth)
        again, edits, repeated_target = minimize(reduced, "full", mismatch, trial)
        self.assertEqual((reduced, [], mismatch), (again, edits, repeated_target))

    def test_focused_lite_case_retains_declarations_without_running_full(self):
        case = Fixture((seeded(731, 1),), focus=("lite", "p1", "nested"))
        render(case, self.root)
        model = (self.root / "Full1.kt").read_text()
        self.assertIn("class Shape<T", model)
        self.assertNotIn("fun full()", model)
        self.assertNotIn("kotlin.reflect", model)
        self.assertFalse((self.root / "Full.kt").exists())
        self.assertEqual(1, (self.root / "Lite1.kt").read_text().count("observe("))

    def test_pinned_input_is_isolated_but_never_edited(self):
        case = Fixture((seeded(87, 0),), tuple(FIXED))
        mismatch = Difference("liteBoundary", "inner-default", "9", "8")
        reduced, _, reduced_target = minimize(case, "lite", mismatch, lambda trial: [mismatch])
        self.assertEqual(mismatch, reduced_target)
        self.assertEqual(Fixture((), ("liteBoundary",)), reduced)


def fold(program, forced=None, operation="mixed"):
    supplied = program.supplied if operation != "omitted" else ()
    if operation == "inner" and "default" not in program.features:
        supplied = program.arguments
    values, defaults = [], []
    for index in program.arguments:
        if index in supplied and index != forced:
            values.append(-index)
        else:
            defaults.append(f"default{index}")
            values.append(-999 if operation == "omitted" and index == forced else program.salt + len(defaults))
    inner = operation == "inner"
    events = ["receiver", *(f"arg{i}" for i in supplied), *defaults, "body" if inner else "fold"]
    value = json.dumps([values, len(defaults)] + ([True] if inner else []), separators=(",", ":"))
    counts = ",".join(f"{e}=1" for e in events)
    return "\t".join(("observe", program.key, operation, value, "", counts, ",".join(events)))


class DynamicWitnessTest(Scratch):
    def test_only_the_parameter_with_a_changed_source_survives(self):
        for operation, number in (("mixed", 15), ("omitted", 15), ("inner", 2)):
            with self.subTest(operation=operation):
                wide = seeded(227, number)
                if operation == "inner":
                    wide = replace(wide, arguments=(0, 30, 31, 32), supplied=(0, 31, 32))
                case = Fixture((wide,))

                def trial(candidate):
                    program, = candidate.programs
                    return compare([fold(program, operation=operation)], fold(program, 31, operation))

                initial, = trial(case)
                reduced, _, reduced_target = minimize(case, "full", initial, trial)
                result, = reduced.programs
                self.assertEqual((31,), result.arguments)
                if operation == "mixed":
                    self.assertEqual((31,), result.supplied)
                final, = trial(reduced)
                self.assertEqual(final, reduced_target)
                self.assertIn("default31" if operation == "omitted" else "arg31", final.expected)
                self.assertNotEqual(initial.expected, final.expected)
                self.assertNotEqual(initial.actual, final.actual)

    def test_rejects_another_parameter_exception_corrupt_count_and_reordered_calls(self):
        wide = replace(seeded(731, 15), arguments=(31, 32), supplied=(31, 32), features=(), nullable=False)
        case = Fixture((wide,), focus=("full", "p15", "mixed"))
        initial = Difference("p15", "mixed", fold(wide), fold(wide, 31))

        def trial(candidate):
            program, = candidate.programs
            failure = fold(program, 31).split("\t")
            wrong = [
                fold(program, 32),
                "\t".join([*failure[:3], "-", "java.lang.IllegalArgumentException", *failure[5:]]),
                fold(program, 31).replace("fold=1", "fold=2"),
                fold(program, 31).replace("default31=1,", "").replace("fold=1", "fold=1,default31=1")
                                 .replace("default31,", "") + ",default31",
            ]
            return [d for row in wrong for d in compare([fold(program)], row)]

        self.assertEqual((case, [], initial), minimize(case, "full", initial, trial))

    def test_a_positional_mask_bug_keeps_the_required_prefix(self):
        for group, width in enumerate(WIDTHS):
            for slot in (30, 31, 32, 62, 63, 64):
                if slot >= width:
                    continue
                with self.subTest(width=width, slot=slot):
                    wide = replace(seeded(227, 6 * group + 3), supplied=tuple(range(width)))
                    case = Fixture((wide,))

                    def trial(candidate):
                        program, = candidate.programs
                        if slot >= len(program.arguments):
                            return []
                        # Removing an earlier argument moves another parameter into the bad slot.
                        forced = program.arguments[slot]
                        return compare([fold(program)], fold(program, forced))

                    reduced, _, target = minimize(case, "full", trial(case)[0], trial)
                    self.assertEqual([target], trial(reduced))
                    self.assertEqual(tuple(range(slot + 1)), reduced.programs[0].arguments)
                    self.assertEqual((slot,), reduced.programs[0].supplied)

    def test_wrong_default_in_the_wrong_order_is_a_second_defect(self):
        wide = replace(seeded(227, 15), arguments=(0, 31, 32), supplied=(31,))
        case = Fixture((wide,), focus=("full", "p15", "mixed"))
        initial = Difference("p15", "mixed", fold(wide), fold(wide, 31))

        def trial(candidate):
            program, = candidate.programs
            if program.arguments != (31, 32) or not program.supplied:
                return []
            # Both defaults now run, but in reverse order. Keep the numbers and
            # event counts consistent with the new execution.
            fields = fold(program, 31).split("\t")
            fields[3] = f"[[{program.salt + 2},{program.salt + 1}],2]"
            fields[5] = "receiver=1,arg31=1,default32=1,default31=1,fold=1"
            fields[6] = "receiver,arg31,default32,default31,fold"
            return compare([fold(program)], "\t".join(fields))

        self.assertEqual((case, [], initial), minimize(case, "full", initial, trial))

    def test_reduces_shared_type_layers_without_hiding_which_type_changed(self):
        case = Fixture((replace(seeded(731, 1), nesting=3, features=("bound",)),))

        def trial(candidate):
            program, = candidate.programs

            def value(leaf):
                shape = leaf
                for level in range(program.nesting):
                    name = "List<" if (program.salt + level) % 2 else "Map<INVARIANT:String<>, "
                    shape = f"{name}INVARIANT:{shape}>"
                return f"s{len(shape)}:{shape}"

            expected = value("T<>?" if program.nullable else "T<>")
            actual = value("T<>" if program.nullable else "T<>?")
            prefix = "observe\tp1\tnested\t"
            reference = prefix + f"[{expected},{expected}]\t\t\t"
            order = (actual, expected) if "bound" in program.features else (expected, actual)
            return compare([reference], prefix + f"[{order[0]},{order[1]}]\t\t\t")

        reduced, _, reduced_target = minimize(case, "lite", trial(case)[0], trial)
        self.assertEqual(trial(reduced)[0], reduced_target)
        self.assertEqual((replace(case.programs[0], nesting=0),), reduced.programs)


class ObservationTest(Scratch):
    def test_detects_value_order_counts_exceptions_and_cause_changes(self):
        row = "observe\tp2\tread\t[1,2]\t\tr=1,a=1\tr,a"
        thrown = "observe\tp2\tthrows.after\t-\tjava.lang.IllegalStateException>java.lang.IllegalArgumentException\t\t"
        (self.root / "Full2.kt").write_text('observe("p2", "read")\nobserve("p2", "throws.after")')
        original = row + "\n" + thrown + "\n"
        wanted = expected(self.root, KOTLIN[0], "full", original)
        self.assertFalse(compare(wanted, original))
        for change in (original.replace("[1,2]", "[2,1]"), original.replace("r=1", "r=2"),
                       original.replace("r,a", "a,r"), original.replace("State", "Access"),
                       original.replace(">java.lang.IllegalArgumentException", ""), row, original + row):
            self.assertTrue(compare(wanted, change), change)
        for bad in ("", row, row + "\n" + row, original + thrown, original.replace("State", "Access"),
                    original.replace("r=1", "r=2")):
            with self.assertRaises(ValueError):
                expected(self.root, KOTLIN[0], "full", bad)

    def test_reviewed_reference_defects_are_pinned_to_source_version_and_both_results(self):
        entries = json.loads((HERE / "reference.json").read_text())
        for key, (surface, file) in FIXED.items():
            folder = self.root / key
            render(Fixture((), (key,)), folder)
            entry = entries[key]
            reference = "\n".join(entry["reference"])
            transformed = "\n".join(entry["transformed"])
            for version in KOTLIN:
                wanted = expected(folder, version, surface, reference)
                self.assertFalse(compare(wanted, transformed))
                self.assertTrue(compare(wanted, reference))
                with self.assertRaises(ValueError):
                    expected(folder, version, surface, transformed)
                if surface == "lite":
                    self.assertEqual(wanted, expected(folder, version, "full", transformed))
                    with self.assertRaises(ValueError):
                        expected(folder, version, "full", reference)
            with self.assertRaises(ValueError):
                expected(folder, "9.0.0", surface, reference)
            (folder / file).write_text("changed source")
            with self.assertRaises(ValueError):
                expected(folder, KOTLIN[-1], surface, reference)

    def test_no_full_on_probe_or_lite_runtime_and_no_lite_on_full_runtime(self):
        version = KOTLIN[0]
        for module in ("oracle", "enabled"):
            folder = self.root / module / "build/bundle"
            folder.mkdir(parents=True)
            dependencies = [module, f"kotlin-stdlib-{version}", f"kotlinx.reflect.lite-{LITE}",
                            f"kotlin-metadata-jvm-{version}"]
            dependencies.extend([f"kotlin-reflect-{version}"] if module == "oracle" else
                                ["reflekt-core-1", "reflekt-runtime-1", "reflekt-lite-1"])
            for dependency in dependencies:
                (folder / f"{dependency}.jar").touch()
            self.assertFalse(any("lite-" in p.name for p in classpath(self.root, version, module, "full")))
            self.assertFalse(any("kotlin-reflect-" in p.name for p in classpath(self.root, version, module, "lite")))
            (folder / "reflekt-fallback-1.jar").touch()
            with self.assertRaises(ValueError):
                classpath(self.root, version, module, "full")
