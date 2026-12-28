"""The mutation observer may score public warnings, never route changes alone."""
from unittest import TestCase

from compiler_mutation.plan import VERSIONS
from compiler_profile_diagnostics import observations
from compiler_profile_evidence import decide
from compiler_profile_grade import witness


INDEXED = "indexed operation may require JVM fallback"
UNSUPPORTED = "unsupported operation requires JVM reflection"
ABSENT = "Lite adapter is absent. Enable reflekt { lite.set(true) }"


def report(unit, summary, rows):
    lines = ["i: Reflekt compilation report: " + summary]
    for ordinal, (site, operation, route, reason) in enumerate(rows, 1):
        where = f"i: integration/compiler_oracles/{unit}.kt:{site} Reflekt"
        lines.append(f"{where} decision {ordinal} {operation} {route} risk={str(bool(reason)).lower()}")
        if reason:
            lines.append(f"{where} REPORT: {operation.split('|')[4]} ({reason})")
    return "\n".join(lines)


def facades(fallback=False):
    route, reason = ("Fallback", ABSENT) if fallback else ("Indexed", INDEXED)
    summary = ("calls=4 constants=0 direct=0 standard=0 " +
               ("indexed=0 fallback=3 unsupported=1 supportedCoverage=0.0%" if fallback else
                "indexed=3 fallback=0 unsupported=1 supportedCoverage=75.0%"))
    return report("Facades", summary, [
        ("7:35", "JAVA|java.lang.Class||FUNCTION|forName|0|kotlin.String|java.lang.Class|false",
         "Unsupported", UNSUPPORTED),
        ("7:63", "LITE|kotlinx.reflect.lite.jvm|java.lang.Class|GET|kotlinPackage|1||kotlinx.reflect.lite.KPackage|false",
         route, reason),
        ("7:77", "LITE|kotlinx.reflect.lite.KPackage|kotlinx.reflect.lite.KPackage|GET|members|0||kotlin.collections.Collection|false",
         route, reason),
        ("7:94", "LITE|kotlinx.reflect.lite.KCallable|kotlinx.reflect.lite.KCallable|GET|name|0||kotlin.String|false",
         route, reason),
    ])


class SourceBoundWarnings(TestCase):
    def test_java_and_lite_fallback_requires_the_same_public_change_on_both_compilers(self):
        normal = observations("facades", facades())
        self.assertEqual(normal, observations("facades"))
        self.assertEqual(normal["REPORT.calls"], 4)
        after = observations("facades", facades(True))
        self.assertEqual(after["REPORT.fallback"], [
            f"7:35 forName ({UNSUPPORTED})", f"7:63 kotlinPackage ({ABSENT})",
            f"7:77 members ({ABSENT})", f"7:94 name ({ABSENT})",
        ])
        hits = {"Facades": [1]}
        before = dict(status="ok", values=normal, caller=None)
        baseline = dict.fromkeys(VERSIONS, (before, hits))
        trial = dict(before, values=after, hits=hits)
        marked = dict.fromkeys(VERSIONS, trial)
        self.assertEqual(decide(baseline, 1, marked)["status"], "repeat")
        plain = dict.fromkeys(VERSIONS, dict(trial, hits={"Facades": []}))
        self.assertEqual(witness("facades", decide(baseline, 1, marked, plain)), "REPORT.fallback")
        plain[VERSIONS[0]] = dict(before, hits={"Facades": []})
        self.assertEqual(decide(baseline, 1, marked, plain)["status"], "unstable")

    def test_a_fallback_must_retain_the_original_call_and_an_exact_public_warning(self):
        log = facades(True)
        for old, new in (("Facades.kt", "Exports.kt"), ("compiler_oracles/", "others/"),
                         ("7:63", "7:64"), ("GET|members", "FUNCTION|members"),
                         ("7:94", "7:77"), ("kotlinPackage|1", "kotlinPackage|0"), ("LITE|", "KOTLIN|"),
                         ("Class||FUNCTION", "Class|java.lang.Class|FUNCTION"), ("KPackage|false", "KPackage|true"),
                         ("java.lang.Class|GET", "kotlin.Any|GET"), ("lite.KPackage|false", "lite.KClass|false"),
                         ("0.0%", "75.0%"), ("calls=4", "calls=5"), (ABSENT, INDEXED),
                         ("Fallback risk=true", "Fallback risk=false"), ("REPORT: name", "REPORT: members")):
            with self.subTest(old=old, new=new), self.assertRaises(ValueError):
                observations("facades", log.replace(old, new))
        hidden = "\n".join(line.replace("Fallback risk=true", "Fallback risk=false")
                           for line in log.splitlines() if ABSENT not in line)
        for bad in (log.rsplit("\n", 1)[0], log + "\n" + log.splitlines()[-1], hidden):
            with self.assertRaises(ValueError):
                observations("facades", bad)

    def test_read_and_write_access_are_distinct_sites_even_when_their_tokens_match(self):
        jvm = "KOTLIN|kotlin.reflect.jvm|kotlin.reflect.KCallable|"
        delegate = "KOTLIN|kotlin.reflect.KProperty1|kotlin.reflect.KProperty1|FUNCTION|getDelegate|0|*|kotlin.Any|false"
        log = report("Accessors", "calls=3 constants=0 direct=0 standard=0 indexed=2 fallback=0 "
                     "unsupported=1 supportedCoverage=66.7%", [
                         ("30:25", jvm + "GET|isAccessible|0||kotlin.Boolean|false", "Indexed", INDEXED),
                         ("31:12", jvm + "SET|isAccessible|0|kotlin.Boolean|kotlin.Unit|false", "Indexed", INDEXED),
                         ("40:29", delegate, "Unsupported", UNSUPPORTED),
                     ])
        expected = observations("accessors")
        self.assertEqual(expected["REPORT.calls"], 22)
        self.assertIn(f"40:29 getDelegate ({INDEXED})", expected["REPORT.fallback"])
        self.assertIn(f"40:29 getDelegate ({UNSUPPORTED})",
                      observations("accessors", log)["REPORT.fallback"])
        for bad in (log.replace("30:25", "34:12"), log.replace("SET|", "GET|"),
                    log.replace("KProperty1", "KProperty2"), log.replace("|*|kotlin.Any", "||kotlin.Any"),
                    log.replace("kotlin.reflect.jvm", "kotlin.reflect.full"), log.replace(UNSUPPORTED, ABSENT)):
            with self.assertRaises(ValueError):
                observations("accessors", bad)

    def test_a_missing_lite_adapter_cannot_explain_a_kotlin_jvm_call(self):
        log = report("Accessors", "calls=1 constants=0 direct=0 standard=0 indexed=0 fallback=1 "
                     "unsupported=0 supportedCoverage=0.0%", [
                         ("40:29", "KOTLIN|kotlin.reflect.KProperty1|kotlin.reflect.KProperty1|"
                          "FUNCTION|getDelegate|0|*|kotlin.Any|false", "Fallback", ABSENT),
                     ])
        with self.assertRaises(ValueError):
            observations("accessors", log)

    def test_binary_annotation_evidence_depends_on_public_warnings_and_not_a_private_trace(self):
        operation = "KOTLIN|kotlin.reflect.KClass|kotlin.reflect.KClass|GET|annotations|0||kotlin.collections.List|false"
        def sample(route, reason):
            counts = "direct=3 standard=0 indexed=0" if route == "Direct" else "direct=0 standard=0 indexed=3"
            return report("SheetReader", f"calls=3 constants=0 {counts} fallback=0 unsupported=0 supportedCoverage=100.0%",
                          [(site, operation, route, reason) for site in ("19:30", "21:30", "22:36")])
        for name in ("binary-layout", "indexed-layout"):
            expected = {"REPORT.calls": 3, "REPORT.fallback": []}
            self.assertEqual(observations(name), expected)
            self.assertEqual(observations(name, sample("Direct", None)), expected)
            self.assertEqual(observations(name, sample("Indexed", None)), expected)
            observed = observations(name, sample("Indexed", INDEXED))
            self.assertEqual(observed["REPORT.fallback"], [
                f"{site} annotations ({INDEXED})" for site in ("19:30", "21:30", "22:36")
            ])
            with self.assertRaises(ValueError):
                observations(name, sample("Direct", INDEXED))


class QuerySites(TestCase):
    def test_loss_of_lite_bridge_is_observable_even_without_warnings(self):
        expected = {"REPORT.calls": 2, "REPORT.fallback": []}
        self.assertEqual(observations("lite"), expected)
        log = report("Lite", "calls=1 constants=1 direct=0 standard=0 indexed=0 fallback=0 unsupported=0 "
                     "supportedCoverage=100.0%", [
                         ("9:41", "LITE|kotlinx.reflect.lite.KClass|kotlinx.reflect.lite.KClass|"
                          "GET|isData|0||kotlin.Boolean|false", "Constant", None),
                     ])
        self.assertEqual(observations("lite", log), {"REPORT.calls": 1, "REPORT.fallback": []})
        with self.assertRaises(ValueError):
            observations("lite", log.replace("kotlinx.reflect.lite", "kotlin.reflect"))

    def test_module_constructors_bind_to_the_dsl_and_both_user_sites(self):
        op = "DSL|io.heapy.reflekt.Reflekt|io.heapy.reflekt.Reflekt|FUNCTION|constructor|2||*|false"
        log = report("ModuleQueries", "calls=2 constants=0 direct=0 standard=0 indexed=2 fallback=0 "
                     "unsupported=0 supportedCoverage=100.0%", [
                         ("17:17", op, "Indexed", INDEXED), ("23:48", op, "Indexed", INDEXED),
                     ])
        expected = observations("module")
        self.assertEqual(expected["REPORT.calls"], 14)
        self.assertTrue(all(" constructor " not in msg for msg in expected["REPORT.fallback"]))
        self.assertEqual(observations("module", log)["REPORT.fallback"],
                         [f"{site} constructor ({INDEXED})" for site in ("17:17", "23:48")])
        for bad in (log.replace("constructor|2", "constructor|1"), log.replace("DSL|", "KOTLIN|"),
                    log.replace("23:48", "17:17"), log.replace("ModuleQueries", "ModuleTypes")):
            with self.assertRaises(ValueError):
                observations("module", bad)

    def test_type_literals_and_class_hierarchy_queries_need_exact_origins(self):
        literal = "KOTLIN|kotlin.reflect||FUNCTION|typeOf|1||kotlin.reflect.KType|false"
        operation = ("KOTLIN|kotlin.reflect.full|kotlin.reflect.KClass|"
                     "GET|allSupertypes|0||kotlin.collections.Collection|false")
        log = report("Hierarchy", "calls=4 constants=0 direct=0 standard=2 indexed=2 fallback=0 "
                     "unsupported=0 supportedCoverage=100.0%", [
                         ("37:45", operation, "Indexed", INDEXED), ("41:33", operation, "Indexed", INDEXED),
                         ("48:22", literal, "Standard", None), ("48:51", literal, "Standard", None),
                     ])
        baseline = observations("hierarchy")
        self.assertEqual(baseline["REPORT.calls"], 19)
        self.assertIn(f"37:45 allSupertypes ({INDEXED})", baseline["REPORT.fallback"])
        self.assertNotIn(f"41:33 allSupertypes ({INDEXED})", baseline["REPORT.fallback"])
        self.assertIn(f"41:33 allSupertypes ({INDEXED})", observations("hierarchy", log)["REPORT.fallback"])
        for bad in (log.replace("48:22", "48:23"), log.replace("typeOf|1", "typeOf|0"),
                    log.replace("reflect||", "reflect|kotlin.reflect.KClass|"),
                    log.replace("kotlin.reflect.full", "kotlin.reflect.KClass")):
            with self.assertRaises(ValueError):
                observations("hierarchy", bad)
