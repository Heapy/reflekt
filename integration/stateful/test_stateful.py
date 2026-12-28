"""Fast checks of edit generation and reduction. The driver exercises the compiler itself."""
import unittest

from .edits import State, generate, minimize, valid
from .oracle import Difference, route_inventory


class StatefulTest(unittest.TestCase):
    def test_seeded_histories_are_replayable(self):
        for seed in range(24):
            edits = generate(seed, 100)
            self.assertEqual(edits, generate(seed, 100))
            self.assertTrue(valid(edits))
            state = State()
            for index, edit in enumerate(edits, 1):
                state = state.change(edit)
                if index % 22 == 0:
                    self.assertEqual(State(), state)
            self.assertTrue(state.expected())

    def test_partial_round_ends_with_an_executable_program(self):
        for count in range(20, 101):
            edits = generate(2501, count)
            self.assertEqual(count, len(edits))
            state = State()
            for edit in edits:
                state = state.change(edit)
            self.assertTrue(state.expected())

    def test_reduce_preserves_dependencies_and_the_terminal_edit(self):
        edits = generate(423, 22)
        end = next(i for i, edit in enumerate(edits) if edit["op"] == "delete")
        reduced = minimize(edits[:end + 1], lambda candidate: any(e["op"] == "annotation" for e in candidate))
        self.assertEqual(["add", "annotation", "delete"], [e["op"] for e in reduced])
        self.assertTrue(valid(reduced))

    def test_remove_unrelated_failure_and_recovery_across_chunk_boundary(self):
        for insert in [(("broken", True), ("repair", 7)), (("private", True), ("revert", "base")),
                       (("dependency", None), ("dependency", "first"))]:
            actions = [("add", "Route"), *insert, ("delete", None)]
            edits = [{"op": op, "value": value} for op, value in actions]
            self.assertEqual([edits[0], edits[-1]], minimize(edits, lambda candidate: True))

    def test_removing_an_already_hidden_declaration_has_no_more_providers_to_remove(self):
        visible = State().change({"op": "add", "value": "Plugin"})
        hidden = visible.change({"op": "visibility", "value": False})
        deleted = hidden.change({"op": "delete", "value": None})
        route_inventory(hidden, [])
        route_inventory(deleted, [])
        with self.assertRaises(Difference):
            route_inventory(visible, [])
        with self.assertRaises(Difference):
            route_inventory(deleted, ["main/routes/entry/ReflektIndex_x.class"])

    def test_precise_invalidation(self):
        baseline = State()
        private = baseline.change({"op": "private", "value": True})
        self.assertEqual(["api/Dependency.kt", "app/Library.kt"], private.dirty(baseline))
        new_default = baseline.change({"op": "library", "value": "changed"})
        self.assertEqual(["api/Dependency.kt"], new_default.dirty(baseline))
        added = baseline.change({"op": "add", "value": "Plugin"})
        self.assertEqual([], baseline.dirty(added))

    def test_drop_unrelated_model_edit_without_switching_the_failing_field(self):
        edits = [{"op": "model", "value": 13}, {"op": "library", "value": "changed"}]

        def difference(history):
            state = State()
            for edit in history:
                state = state.change(edit)
            expected = state.expected()
            actual = [row.replace("library=changed", "library=base") for row in expected]
            return Difference("fresh execution", expected, actual)

        witness = difference(edits).witness
        reduced = minimize(edits, lambda candidate: difference(candidate).witness == witness)
        self.assertEqual(edits[1:], reduced)
        expected = State().change(edits[1]).expected()
        for other in (list(reversed(expected)), expected[1:], expected * 2,
                      [row.replace("library=changed", "library=stale") for row in expected],
                      State().change(edits[0]).change(edits[1]).expected()):
            self.assertNotEqual(expected, other)
            self.assertNotEqual(witness, Difference("fresh execution", expected, other).witness)
