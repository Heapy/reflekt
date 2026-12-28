from pathlib import Path
from subprocess import CompletedProcess
from tempfile import TemporaryDirectory
from unittest import TestCase
from zipfile import ZipFile

import type_relations as matrix


class TypeRelationChecksTest(TestCase):
    def test_missing_duplicate_unknown_and_extra_answers_fail(self):
        names = ["Int", "String"]
        valid = "0 10\n1 01\n"
        rows = matrix.decode(valid, names)
        for bad in ("0 10", "0 10\n0 01", "0 1?\n1 01", "0 1\n1 01", valid + "2 00"):
            with self.subTest(bad=bad), self.assertRaises(ValueError):
                matrix.decode(bad, names)
        with self.assertRaisesRegex(ValueError, "Int <: String"):
            matrix.compare(names, rows, matrix.decode("0 11\n1 01", names))

    def test_constant_oracles_cannot_pass_even_when_all_programs_agree(self):
        names = matrix.tokens()
        for bit in "01":
            with self.assertRaises(ValueError):
                matrix.verify_oracle(names, [bit * len(names)] * len(names))

    def test_both_invocations_must_be_rewritten_exactly_once(self):
        calls = [f"invokestatic #1 // Method io/heapy/reflekt/runtime/ClassOperationsKt.indexedIs{op}:"
                 "(Lkotlin/reflect/KType;Lkotlin/reflect/KType;)Z"
                 for op in ("SubtypeOf", "SupertypeOf")]
        code = "\n".join(calls)
        matrix.verify_bytecode(code)
        for altered in (calls[0], code + "\n" + calls[0], code + "\ninvokestatic #3 // Method kotlin/reflect/full/KTypes",
                        code.replace("ClassOperationsKt", "UnrelatedKt", 1), code.replace(";)Z", ";)I", 1)):
            with self.subTest(altered=altered), self.assertRaises(ValueError):
                matrix.verify_bytecode(altered)

    def test_both_reported_risks_must_match_their_actual_call_sites(self):
        rows = ["info: reflekt compilation report: calls=2 constants=0 direct=0 standard=0 "
                "indexed=2 fallback=0 unsupported=0 supportedCoverage=100.0%"]
        for index, (name, location) in enumerate((("isSubtypeOf", "7:25"), ("isSupertypeOf", "8:18")), 1):
            site = f"Reflection.kt:{location}: info: reflekt"
            key = f"KOTLIN|kotlin.reflect.full|kotlin.reflect.KType|FUNCTION|{name}|0|kotlin.reflect.KType|kotlin.Boolean|false"
            rows.extend([f"{site} decision {index} {key} Indexed risk=true",
                         f"{site} REPORT: {name} (indexed operation may require JVM fallback)"])
        log = "\n".join(rows)
        matrix.verify_trace(log)
        for altered in (log.replace("risk=true", "risk=false", 1), log.replace("isSupertypeOf", "isSubtypeOf"),
                        log.replace("8:18: info: reflekt REPORT", "7:25: info: reflekt REPORT"), "\n".join(rows[:-1]),
                        log.replace("kotlin.reflect.KType", "kotlin.reflect.KClass", 1),
                        log.replace("Reflection.kt", "Unrelated.kt"), log.replace("8:18", "7:25"),
                        log.replace("indexed operation may require JVM fallback", "unknown", 1)):
            with self.subTest(altered=altered), self.assertRaises(ValueError):
                matrix.verify_trace(altered)

    def test_the_foreign_control_must_fail_at_the_subtype_helper(self):
        message = "UnsupportedOperationException: No Reflekt metadata\n at a.indexedIsSubtypeOf(Unknown)"
        matrix.verify_control("lowered", CompletedProcess([], 1, "", message))
        for status, output, error in ((0, "true", ""), (1, "", "unrelated"), (1, "", message.splitlines()[0])):
            with self.assertRaises(ValueError):
                matrix.verify_control("lowered", CompletedProcess([], status, output, error))

    def test_partial_relations_distinguish_unknown_from_false_and_confirm_fallback(self):
        for mode, marker in (("core", "null"), ("lowered", "missing"), ("full", None), ("fallback", None)):
            output = f"""class {marker or "true"}
enum {marker or "true"}
star {marker or "true"}
in {marker or "true"}
specific {marker or "false"}
top true
first false
last false
possible {marker or "true"}
firstVariance false
lastVariance false
"""
            matrix.verify_partial(mode, output)
            for row in output.splitlines():
                label, result = row.split()
                for bad in ("null", "missing", "true", "false"):
                    if bad != result:
                        with self.subTest(mode=mode, label=label, bad=bad), self.assertRaises(ValueError):
                            matrix.verify_partial(mode, output.replace(row, f"{label} {bad}"))
            for bad in (output + output, output.split("\n", 1)[1]):
                with self.assertRaises(ValueError):
                    matrix.verify_partial(mode, bad)

    def test_renamed_reflection_dependencies_do_not_pass_the_runtime_check(self):
        with TemporaryDirectory() as folder:
            jar = Path(folder) / "host.jar"
            for entry in ("kotlin/reflect/full/KTypes.class", "kotlinx/reflect/lite/KType.class",
                          "META-INF/services/io.heapy.reflekt.platform.PlatformFallback"):
                with ZipFile(jar, "w") as archive:
                    archive.writestr(entry, b"")
                with self.assertRaises(ValueError):
                    matrix.verify_runtime(str(jar))
