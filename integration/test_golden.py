import unittest

from classfiles import TOOLS, Report
from golden import bytecode_for, compare, ir_event, ir_fragments, jvm_sequence, source_decisions, verify_pair_flags


class GoldenTest(unittest.TestCase):
    def test_pair_dispatch_hint_belongs_to_the_exact_shared_reference(self):
        pair = ('ARG signature: CONST String type=kotlin.String value="plus(I)I"\n'
                'ARG arity: CONST Int type=kotlin.Int value=2\n'
                'ARG flags: CONST Int type=kotlin.Int value=134217860')
        other = pair.replace("plus(I)I", "other(I)I")
        verify_pair_flags(pair + "\n" + other)
        for invalid in (pair.replace("134217860", "132"), pair.replace("value=2", "value=3"), pair + "\n" + pair):
            with self.assertRaisesRegex(ValueError, "scalar dispatch"):
                verify_pair_flags(invalid + "\n" + other)

    def test_adjacent_compilers_only_accept_the_reviewed_variant(self):
        events = ["before", {"2.4.21": ["A", "B"], "2.5.0": ["C"]}, "after"]
        self.assertEqual(bytecode_for(events, "2.4.21"), ["before", "A", "B", "after"])
        self.assertEqual(bytecode_for(events, "2.5.0"), ["before", "C", "after"])
        with self.assertRaises(KeyError):
            bytecode_for(events, "unreviewed")

    def test_decisions_ignore_offsets_but_preserve_operation_route_and_risk(self):
        source = TOOLS / "fixtures/static/Static.kt"
        line = next(i for i, text in enumerate(source.read_text().splitlines(), 1)
                    if text.startswith("fun literalFlag("))
        operation = "KOTLIN|kotlin.reflect.KClass|kotlin.reflect.KClass|GET|isFinal|0||kotlin.Boolean|false"
        log = (f"i: /path/Static.kt:{line}:11 Reflekt decision 1 {operation} Constant risk=false\n"
               "Reflekt compilation report: calls=1 constants=1 direct=0 standard=0 indexed=0 fallback=0 unsupported=0 supportedCoverage=100.0%")
        expected = {"Static.kt:literalFlag": [operation + " Constant"]}
        self.assertEqual(source_decisions(log.replace(":11 ", ":113 ")), expected)
        for changed in (log.replace("risk=false", "risk=true"), log.replace("isFinal", "isOpen"),
                        log.replace("Constant", "Direct").replace("constants=1 direct=0", "constants=0 direct=1")):
            with self.assertRaisesRegex(ValueError, "decisions"):
                compare("decisions", expected, source_decisions(changed))

    def test_mutable_entry_guard_distinguishes_writes_from_reads(self):
        field = "'var tmp7: kotlin.Boolean [var] declared in fixture.Factory'"
        self.assertEqual(ir_event("SET_VAR " + field), "SET var tmp#")
        self.assertEqual(ir_event("GET_VAR " + field), "GET var tmp#")
        self.assertEqual(ir_event("GET_VAR 'val tmp8: kotlin.Int'"), "GET tmp#")
        with self.assertRaisesRegex(ValueError, "Unrecognized"):
            ir_event("SET_VAR 'unknown shape'")

    def test_ir_stops_at_next_declaration_and_preserves_receiver_count(self):
        key = "Dynamic.kt:literalCall"
        header = "  FILE fqName:golden fileName:/tmp/Dynamic.kt\n    FUN name:literalCall visibility:public\n"
        call = "        CALL 'public final fun receiver (): golden.Target declared in golden' type=golden.Target\n"
        end = "    CLASS CLASS name:Ignored\n" + call
        expected = {key: ["CALL golden.receiver"]}
        self.assertEqual(ir_fragments(header + call + end, {key}), expected)
        with self.assertRaisesRegex(ValueError, "receiver"):
            compare("receiver", expected, ir_fragments(header + call * 2 + end, {key}))
        with self.assertRaisesRegex(ValueError, "Missing IR method"):
            ir_fragments("", {key})
        with self.assertRaisesRegex(ValueError, "Unrecognized"):
            ir_event("CALL 'unrecognized target'")
        self.assertEqual(ir_event("GET_VAR 'val tmp12: golden.Target'"), "GET tmp#")

    def test_jvm_ignores_lambda_ordinals_but_checks_typed_target_and_runtime_filtering(self):
        owner = "golden/StaticKt"
        wrapper = owner + ".literalMember()V"
        helper = owner + "$literalMember$"
        def data(ordinal, name):
            nested = helper + str(ordinal)
            return Report((
                ("METHOD", owner, "literalMember", "()V", "9", "2"),
                ("METHOD", nested, "invoke", "(I)I", "17", "9"),
                ("ACCESS", wrapper, "GETSTATIC", nested, "INSTANCE", "L" + nested + ";"),
                ("CALL", nested + ".invoke(I)I", "INVOKEVIRTUAL", "golden/Target", name, "(I)I"),
            ))
        expected = jvm_sequence(data(1, "plus"), wrapper)
        self.assertEqual(jvm_sequence(data(7, "plus"), wrapper), expected)
        with self.assertRaisesRegex(ValueError, "target"):
            compare("target", expected, jvm_sequence(data(7, "minus"), wrapper))
        addition = ("CALL", wrapper, "INVOKEINTERFACE", "java/util/List", "iterator", "()Ljava/util/Iterator;")
        with self.assertRaisesRegex(ValueError, "filter"):
            compare("filter", expected, jvm_sequence(Report((*data(7, "plus").rows, addition)), wrapper))


if __name__ == "__main__":
    unittest.main()
