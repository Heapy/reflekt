"""Bound the observable row-size contract and keep it separate from side-effecting IR generation."""
from unittest import TestCase

from component_oracles import specification as spec


class RegistrationCosts(TestCase):
    def test_only_read_only_helpers_are_selected(self):
        for method in ("payloadSize", "annotationSize", "tokenSize", "registrationSize", "rowSize"):
            self.assertEqual(spec.BATCH_METHODS.get(method), "weights")
        for method in ("registrationBatches", "batchHelpers"):
            self.assertNotIn(method, spec.BATCH_METHODS)

    def test_consecutive_boundaries_differ_for_property_target_and_accessor_annotations(self):
        values = spec.ANSWERS["weights"]
        self.assertEqual(values["batch.mutable"], 1020)
        self.assertEqual(values["batch.readOnly"], 1023)
        self.assertEqual(values["batch.tagged"], 1012)
        self.assertEqual(values["batch.nested"], 1025)
        self.assertEqual(values["payload.variable"], 3)
        self.assertEqual(values["payload.pending"], 1)
        self.assertEqual(values["payload.omitted"], 2)
