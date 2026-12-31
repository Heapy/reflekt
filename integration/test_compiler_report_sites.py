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
    summary = ("calls=6 constants=0 direct=0 standard=1 " +
               ("indexed=1 fallback=3 unsupported=1 supportedCoverage=20.0%" if fallback else
                "indexed=4 fallback=0 unsupported=1 supportedCoverage=80.0%"))
    return report("Facades", summary, [
        ("7:35", "JAVA|java.lang.Class||FUNCTION|forName|0|kotlin.String|java.lang.Class|false",
         "Unsupported", UNSUPPORTED),
        ("7:63", "LITE|kotlinx.reflect.lite.jvm|java.lang.Class|GET|kotlinPackage|1||kotlinx.reflect.lite.KPackage|false",
         route, reason),
        ("7:77", "LITE|kotlinx.reflect.lite.KPackage|kotlinx.reflect.lite.KPackage|GET|members|0||kotlin.collections.Collection|false",
         route, reason),
        ("7:94", "LITE|kotlinx.reflect.lite.KCallable|kotlinx.reflect.lite.KCallable|GET|name|0||kotlin.String|false",
         route, reason),
        ("11:39", "DSL|io.heapy.reflekt.Reflekt|io.heapy.reflekt.Reflekt|FUNCTION|topLevelFunctions|0||kotlin.collections.List|false",
         "Indexed", None),
        ("12:39", "KOTLIN|kotlin.reflect.KCallable|kotlin.reflect.KCallable|GET|name|0||kotlin.String|false",
         "Standard", None),
    ])


class SourceBoundWarnings(TestCase):
    def test_internal_overload_lookup_binds_warnings_to_the_declared_or_inherited_query(self):
        baseline = observations("internal-paths")
        self.assertEqual(baseline["REPORT.calls"], 23)
        warnings = baseline["REPORT.fallback"]
        self.assertEqual(len(warnings), 16)
        self.assertIn(f"41:67 members ({INDEXED})", warnings)
        self.assertIn(f"43:68 memberProperties ({INDEXED})", warnings)
        self.assertNotIn(f"42:31 declaredMemberFunctions ({INDEXED})", warnings)
        summary = "calls=1 constants=0 direct=0 standard=0 indexed=1 fallback=0 unsupported=0 supportedCoverage=100.0%"
        signature = ("KOTLIN|kotlin.reflect.full|kotlin.reflect.KClass|GET|declaredMemberFunctions|0||"
                     "kotlin.collections.Collection|false")
        changed = report("InternalQueries", summary, [("42:31", signature, "Indexed", INDEXED)])
        self.assertEqual(observations("internal-paths", changed)["REPORT.fallback"],
                         [f"42:31 declaredMemberFunctions ({INDEXED})"])
        for invalid in (changed.replace("42:31 Reflekt REPORT", "43:68 Reflekt REPORT"),
                        changed.replace("declaredMemberFunctions", "memberFunctions"),
                        changed.rsplit("\n", 1)[0]):
            with self.assertRaises(ValueError):
                observations("internal-paths", invalid)

    def test_command_help_warning_needs_the_public_message_on_the_enum_query(self):
        summary = ("calls=3 constants=1 direct=0 standard=1 indexed=1 fallback=0 unsupported=0 "
                   "supportedCoverage=100.0%")
        query = ("KOTLIN|kotlin.reflect.full|kotlin.reflect.KClass|GET|declaredMemberFunctions|0||"
                 "kotlin.collections.Collection|false")

        def commands(reason):
            return report("Commands", summary, [
                ("14:29", query, "Indexed", reason),
                ("14:62", "KOTLIN|kotlin.reflect.KCallable|kotlin.reflect.KCallable|GET|name|0||kotlin.String|false",
                 "Standard", None),
                ("19:32", "KOTLIN|kotlin.reflect.KClass|kotlin.reflect.KClass|GET|simpleName|0||kotlin.String|false",
                 "Constant", None),
            ])

        self.assertEqual(observations("commands", commands(None)), observations("commands"))
        changed = commands(INDEXED)
        self.assertEqual(observations("commands", changed), {
            "REPORT.calls": 3, "REPORT.fallback": [f"14:29 declaredMemberFunctions ({INDEXED})"],
        })
        for bad in (changed.replace("14:29 Reflekt REPORT", "14:62 Reflekt REPORT"),
                    changed.replace("declaredMemberFunctions", "memberFunctions"),
                    "\n".join(line for line in changed.splitlines() if "REPORT:" not in line)):
            with self.assertRaises(ValueError):
                observations("commands", bad)

    def test_java_and_lite_fallback_requires_the_same_public_change_on_both_compilers(self):
        normal = observations("facades", facades())
        self.assertEqual(normal, observations("facades"))
        self.assertEqual(normal["REPORT.calls"], 6)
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
                         ("20.0%", "80.0%"), ("calls=6", "calls=7"), (ABSENT, INDEXED),
                         ("topLevelFunctions", "types"), ("12:39", "11:39"),
                         ("Fallback risk=true", "Fallback risk=false"), ("REPORT: name", "REPORT: members")):
            with self.subTest(old=old, new=new), self.assertRaises(ValueError):
                observations("facades", log.replace(old, new))
        hidden = "\n".join(line.replace("Fallback risk=true", "Fallback risk=false")
                           for line in log.splitlines() if ABSENT not in line)
        missing = "\n".join(line for line in log.splitlines() if "REPORT: name" not in line)
        for bad in (log.rsplit("\n", 1)[0], log + "\n" + log.splitlines()[-1], hidden, missing):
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
    def test_projected_keys_distinguish_receiver_fallback_from_indexed_lookup(self):
        require_class = "class index requires a KClass receiver"
        star = ("KOTLIN|kotlin.reflect.full|kotlin.reflect.KClassifier|"
                "GET|starProjectedType|0||kotlin.reflect.KType|false")
        literal = "KOTLIN|kotlin.reflect||FUNCTION|typeOf|1||kotlin.reflect.KType|false"

        def projected(erased):
            routes = ("indexed=1 fallback=1 unsupported=0 supportedCoverage=50.0%" if erased else
                      "indexed=2 fallback=0 unsupported=0 supportedCoverage=100.0%")
            return report("ProjectedKeys", "calls=4 constants=0 direct=0 standard=2 " + routes, [
                ("16:22", star, "Indexed", INDEXED),
                ("17:25", star, "Fallback" if erased else "Indexed", require_class if erased else INDEXED),
                ("26:39", literal, "Standard", None),
                ("27:45", literal, "Standard", None),
            ])

        log = projected(True)
        expected = observations("projected-keys")
        self.assertEqual(observations("projected-keys", log), expected)
        self.assertEqual(expected["REPORT.fallback"], [
            f"16:22 starProjectedType ({INDEXED})", f"17:25 starProjectedType ({require_class})",
        ])
        self.assertEqual(observations("projected-keys", projected(False))["REPORT.fallback"],
                         [f"{site} starProjectedType ({INDEXED})" for site in ("16:22", "17:25")])
        for bad in (log.replace(require_class, ABSENT), log.replace("KClassifier", "KClass"),
                    log.replace("17:25 Reflekt REPORT", "16:22 Reflekt REPORT")):
            with self.assertRaises(ValueError):
                observations("projected-keys", bad)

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


class FusedLookupTest(TestCase):
    def test_only_the_complete_repeated_lookup_can_explain_two_extra_calls(self):
        getter = "KOTLIN|kotlin.reflect.KProperty1|kotlin.reflect.KProperty1|FUNCTION|get|0|*|*|false"
        callable_ = "KOTLIN|kotlin.reflect.KCallable|kotlin.reflect.KCallable|"
        access = "KOTLIN|kotlin.reflect.jvm|kotlin.reflect.KCallable|"
        full = "KOTLIN|kotlin.reflect.full|kotlin.reflect.KCallable|"
        name = callable_ + "GET|name|0||kotlin.String|false"
        read = access + "GET|isAccessible|0||kotlin.Boolean|false"
        write = access + "SET|isAccessible|0|kotlin.Boolean|kotlin.Unit|false"
        first = [
            ("21:87", getter, "Standard", None), ("22:86", getter, "Standard", None),
            ("26:31", "KOTLIN|kotlin.reflect.full|kotlin.reflect.KClass|GET|declaredMemberProperties|"
             "1||kotlin.collections.Collection|false", "Direct", None),
            ("26:73", name, "Standard", None), ("30:47", getter, "Standard", None),
            ("32:25", callable_ + "FUNCTION|call|0|kotlin.Array...|*|false", "Indexed", INDEXED),
        ]
        lookup = [
            ("33:51", name, "Standard", None),
            ("33:31", "KOTLIN|kotlin.reflect.KClass|kotlin.reflect.KClass|GET|members|"
             "0||kotlin.collections.Collection|false", "Indexed", None),
        ]
        last = [
            ("34:25", read, "Indexed", INDEXED), ("35:12", write, "Indexed", INDEXED),
            ("36:53", callable_ + "GET|parameters|0||kotlin.collections.List|false", "Indexed", INDEXED),
            ("36:26", full + "FUNCTION|callSuspendBy|1|kotlin.collections.Map|*|true", "Indexed", INDEXED),
            ("37:25", full + "FUNCTION|callSuspend|1|kotlin.Array...|*|true", "Indexed", INDEXED),
            ("38:12", write, "Indexed", INDEXED), ("39:24", read, "Indexed", INDEXED),
        ]

        def sample(rows):
            standard = sum(route == "Standard" for _, _, route, _ in rows)
            return report("Handles", f"calls={len(rows)} constants=0 direct=1 standard={standard} "
                          f"indexed={len(rows) - standard - 1} fallback=0 unsupported=0 supportedCoverage=100.0%", rows)

        normal = observations("handles", sample(first + lookup + last))
        self.assertEqual(normal, observations("handles"))
        self.assertEqual(normal["REPORT.calls"], 15)
        doubled = sample(first + lookup + lookup[::-1] + last)
        self.assertEqual(observations("handles", doubled), {**normal, "REPORT.calls": 17})
        for bad in (sample(first + lookup + lookup[:1] + last), sample(first + lookup * 3 + last),
                    sample(first + lookup + [first[3], lookup[1]] + last),
                    sample(first[:-1] + lookup + lookup[::-1] + last),
                    sample(first + lookup + [lookup[1], ("33:51", name, "Indexed", None)] + last),
                    doubled.replace("|*|true", "|*|false"), doubled.replace("kotlin.collections.Map", "kotlin.Array..."),
                    doubled.replace("|members|", "|constructors|"), doubled.replace("indexed=10", "indexed=9")):
            with self.assertRaises(ValueError):
                observations("handles", bad)
