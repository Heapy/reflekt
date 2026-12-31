import unittest

from compiler_audit import observations
from compiler_profile_diagnostics import SAFE_SITES, WARNINGS, binding_signature, class_signature
from compiler_profile_inputs import PROFILES

VALUE = PROFILES["selectors"][-1]


def selector_log(variant="normal"):
    rows = [(18, 21, "members"), (18, 41, "name"), (19, 22, "members")]
    if variant != "omitted":
        rows.append((19, 42, "name"))
    if variant == "doubled":
        rows += [(19, 22, "members"), (19, 42, "name")]
    rows += [(21, 14, "members"), (21, 37, "name"), (21, 55, "name"), (25, 35, "name"), (25, 48, "call")]
    standard = sum(name == "name" for _, _, name in rows)
    lines = [f"info: reflekt compilation report: calls={len(rows)} constants=0 direct=0 standard={standard} "
             f"indexed={len(rows) - standard} fallback=0 unsupported=0 supportedCoverage=100.0%"]
    labels = iter([", get", ", get #2"]) if variant == "doubled" else iter([""])
    for index, (line, column, name) in enumerate(rows, 1):
        site = f"Selectors.kt:{line}:{column}: info: reflekt"
        owner = "kotlin.reflect.KClass" if name == "members" else "kotlin.reflect.KCallable"
        shape = {"name": "GET|name|0||kotlin.String", "members": "GET|members|0||kotlin.collections.Collection",
                 "call": "FUNCTION|call|0|kotlin.Array...|*"}[name]
        decision = "Standard risk=false" if name == "name" else "Indexed risk=true"
        lines.append(f"{site} decision {index} KOTLIN|{owner}|{owner}|{shape}|false {decision}")
        if name != "name":
            label = next(labels) if line == 19 else ""
            lines.append(f"{site} REPORT: {name} (indexed operation may require JVM fallback{label})")
    return "\n".join(lines) + "\n"


class PublicReportTest(unittest.TestCase):
    def observe(self, text):
        return observations("selectors", VALUE, {"Selectors": text}, True)

    def test_only_the_fused_predicate_can_be_omitted_or_repeated(self):
        for variant, count in (("normal", 9), ("omitted", 8), ("doubled", 11)):
            self.assertEqual(self.observe(selector_log(variant))["values"], {"application": VALUE, "REPORT.calls": count})
        doubled = selector_log("doubled")
        for bad in (doubled.replace(", get #2", ", get"), doubled.replace("19:42", "18:41"),
                    doubled.replace("KClass", "KType"), doubled.replace("Selectors.kt", "Other.kt"),
                    doubled.replace("19:22", "18:21"), doubled.replace("GET|name", "FUNCTION|name")):
            self.assertEqual(self.observe(bad)["status"], "report_error")

    def test_an_invalid_report_blocks_a_repeated_application_change(self):
        current = selector_log()
        for bad in (current.replace("indexed=4", "indexed=-4"), current.replace("calls=9", "calls=-1"),
                    current.replace("risk=true", "risk=false"), current + current, ""):
            for output in (VALUE, VALUE.replace("left", "right")):
                self.assertEqual(observations("selectors", output, {"Selectors": bad}, True)["status"], "report_error")

    def test_library_replacement_cannot_mask_a_missing_or_malformed_caller_report(self):
        empty = ("info: reflekt compilation report: calls=0 constants=0 direct=0 standard=0 "
                 "indexed=0 fallback=0 unsupported=0 supportedCoverage=n/a")
        header = ("info: reflekt compilation report: calls=3 constants=0 direct=3 standard=0 "
                  "indexed=0 fallback=0 unsupported=0 supportedCoverage=100.0%")
        decision = ("KOTLIN|kotlin.reflect.KClass|kotlin.reflect.KClass|"
                    "GET|annotations|0||kotlin.collections.List|false Direct risk=false")
        sites = ("14:33", "17:36", "18:33")
        query = "\n".join([header] + [f"PolicyReader.kt:{site}: info: reflekt decision {number} {decision}"
                                     for number, site in enumerate(sites, 1)])

        def observe(reader, dependency):
            logs = {"PolicyReader": reader, "CurrentPolicy": dependency}
            return observations("live-policy", PROFILES["live-policy"][-1], logs, True)

        self.assertEqual(observe(query, empty)["values"]["REPORT.calls"], 3)
        self.assertEqual(observe(empty, empty)["values"]["REPORT.calls"], 0)
        for reader, library in [(query, ""), ("", empty), (empty, query), (query, query),
                                (query.replace("14:33", "15:33"), empty),
                                (query.replace("17:36", "17:37"), empty),
                                (query.replace("18:33", "17:36"), empty),
                                (query.replace("PolicyReader", "CurrentPolicy"), empty)]:
            with self.subTest(reader=reader, library=library):
                self.assertEqual(observe(reader, library)["status"], "report_error")

    def test_partial_full_migration_reports_only_publicly_observable_losses(self):
        token = "KOTLIN|kotlin.reflect.KClass|kotlin.reflect.KClass|GET|"
        site = "Migration.kt:11:24: info: reflekt "
        header = ("info: reflekt compilation report: calls=2 constants=1 direct=0 standard=0 indexed=1 "
                  "fallback=0 unsupported=0 supportedCoverage=100.0%")
        first = ("Migration.kt:10:35: info: reflekt decision 1 " + token +
                 "isFinal|0||kotlin.Boolean|false Constant risk=false")
        second = site + "decision 2 " + token + "members|0||kotlin.collections.Collection|false Indexed risk=true"
        warning = site + "REPORT: members (indexed operation may require JVM fallback)"
        def observe(log):
            return observations("migration", PROFILES["migration"][-1], {"Migration": log}, True)
        text = "\n".join((header, first, second, warning))
        values = observe(text)["values"]
        self.assertEqual(values["REPORT.calls"], 2)
        self.assertEqual(values["REPORT.fallback"], ["11:24 members (indexed operation may require JVM fallback)"])
        # A changed lowering strategy alone is not a warning or a missing operation.
        changed = text.replace("Constant risk", "Direct risk").replace("constants=1 direct=0", "constants=0 direct=1")
        self.assertEqual(observe(changed)["values"], values)
        for bad in (text.replace("KClass", "KType"), text.replace("11:24", "11:25"),
                    text.replace("GET|members", "FUNCTION|members"), text.replace("Collection", "List"),
                    text.replace("Indexed risk=true", "Indexed risk=false"), text.replace("calls=2", "calls=1"),
                    text.replace("may require", "must use"), text.replace(warning, ""), ""):
            with self.subTest(log=bad):
                self.assertEqual(observe(bad)["status"], "report_error")

    def test_inherited_calls_keep_their_dispatch_receiver_and_independent_warnings(self):
        from compiler_profile_diagnostics import observations as expected
        from compiler_profile_inputs import PARTIAL

        name = "dispatch-views"
        self.assertIn(name, PARTIAL)

        def observe(text):
            return observations(name, PROFILES[name][-1], {"Parcel": text}, True)

        header = ("info: reflekt compilation report: calls=6 constants=0 direct=2 standard=0 indexed=4 "
                  "fallback=0 unsupported=0 supportedCoverage=100.0%")
        query = "KOTLIN|kotlin.reflect.KClass|kotlin.reflect.KClass|GET|objectInstance|0||*|false Direct risk=false"
        getter = ("KOTLIN|kotlin.reflect.KProperty1|kotlin.reflect.KProperty1|GET|getter|0||kotlin.reflect.KProperty1.Getter"
                  "|false Indexed risk=true")
        call = "KOTLIN|kotlin.reflect.{}|kotlin.reflect.KCallable|FUNCTION|call|0|kotlin.Array...|*|false"
        indexed = "indexed operation may require JVM fallback"
        unsupported = "unsupported operation requires JVM reflection"

        def transcript(owners, changed=False):
            report = header
            if changed:
                report = report.replace("indexed=4", "indexed=2").replace("unsupported=0", "unsupported=2")
                report = report.replace("100.0%", "66.7%")
            lines = [report, f"Parcel.kt:12:33: info: reflekt decision 1 {query}",
                     f"Parcel.kt:13:32: info: reflekt decision 2 {query}",
                     f"Parcel.kt:14:65: info: reflekt decision 3 {getter}",
                     f"Parcel.kt:14:65: info: reflekt REPORT: getter ({indexed})"]
            for i, (site, owner) in enumerate(zip(("17:22", "18:27", "19:26"), owners, strict=True), 4):
                route, warning = ("Unsupported", unsupported) if changed and i < 6 else ("Indexed", indexed)
                lines += [f"Parcel.kt:{site}: info: reflekt decision {i} {call.format(owner)} {route} risk=true",
                          f"Parcel.kt:{site}: info: reflekt REPORT: call ({warning})"]
            return "\n".join(lines)

        base = observe(transcript(["KCallable"] * 3))["values"]
        self.assertEqual(base, {"application": "parcel|true|true|rush|rush|rush|rush", **expected(name)})
        derived = ["KProperty1.Getter", "KFunction", "KCallable"]
        self.assertEqual(observe(transcript(derived))["values"], base)
        changed = transcript(derived, True)
        self.assertEqual(observe(changed)["values"]["REPORT.fallback"],
                         [f"14:65 getter ({indexed})", f"17:22 call ({unsupported})",
                          f"18:27 call ({unsupported})", f"19:26 call ({indexed})"])
        incomplete = changed.splitlines()
        incomplete = "\n".join(incomplete[:-2]).replace("calls=6", "calls=5").replace("indexed=2", "indexed=1")
        incomplete = incomplete.replace("66.7%", "60.0%")
        for bad in (incomplete, changed.replace("KFunction|", "KProperty1.Getter|"),
                    changed.replace("KCallable|kotlin.reflect", "KFunction|kotlin.reflect"),
                    changed.replace("KCallable|FUNCTION", "KFunction|FUNCTION"),
                    changed.replace("kotlin.Array...", "kotlin.Array"),
                    changed.replace("17:22", "18:27"), changed.replace("unsupported operation", "unknown call")):
            with self.subTest(bad=bad):
                self.assertEqual(observe(bad)["status"], "report_error")

    def test_the_same_property_name_does_not_make_two_reflection_calls(self):
        from compiler_profile_diagnostics import observations as expected
        from compiler_profile_inputs import PARTIAL
        self.assertIn("product", PARTIAL)
        self.assertEqual(expected("product"), {"REPORT.calls": 2, "REPORT.fallback": []})
        log = "\n".join((
            "info: reflekt compilation report: calls=1 constants=0 direct=0 standard=0 indexed=0 fallback=0 "
            "unsupported=1 supportedCoverage=0.0%",
            "Product.kt:10:25: info: reflekt decision 1 KOTLIN|boundary.Product|boundary.Product|GET|annotations|0||"
            "kotlin.String|false Unsupported risk=true",
            "Product.kt:10:25: info: reflekt REPORT: annotations (unsupported operation requires JVM reflection)",
        ))

        def observe(text):
            return observations("product", PROFILES["product"][-1], {"Product": text}, True)

        self.assertEqual(observe(log)["values"]["REPORT.fallback"],
                         ["10:25 annotations (unsupported operation requires JVM reflection)"])
        for bad in (log.replace("10:25", "12:35"), log.replace("Product|", "Registry|"),
                    log.replace("String", "List"), log.replace("Unsupported", "Indexed"),
                    log.rsplit("\n", 1)[0], log.replace("KOTLIN|", "DSL|")):
            with self.subTest(bad=bad):
                self.assertEqual(observe(bad)["status"], "report_error")

    def test_a_business_api_must_not_look_like_reflection(self):
        false_positive = "\n".join((
            "info: reflekt compilation report: calls=1 constants=0 direct=0 standard=0 indexed=0 fallback=0 "
            "unsupported=1 supportedCoverage=0.0%",
            "Owned.kt:11:26: info: reflekt decision 1 KOTLIN|boundary.Registry|boundary.Registry|GET|members|0||"
            "kotlin.String|false Unsupported risk=true",
            "Owned.kt:11:26: info: reflekt REPORT: members (unsupported operation requires JVM reflection)",
        ))
        def observe(log):
            return observations("owned", PROFILES["owned"][-1], {"Owned": log}, True)
        values = observe(false_positive)["values"]
        self.assertEqual(values["REPORT.calls"], 1)
        self.assertEqual(values["REPORT.fallback"], ["11:26 members (unsupported operation requires JVM reflection)"])
        cause = (false_positive.replace("11:26", "18:20").replace("members", "cause")
                 .replace("boundary.Registry", "java.lang.reflect.InvocationTargetException")
                 .replace("kotlin.String", "kotlin.Throwable").replace("KOTLIN|", "JAVA|"))
        self.assertEqual(observe(cause)["values"]["REPORT.fallback"],
                         ["18:20 cause (unsupported operation requires JVM reflection)"])
        for bad in (cause.replace("18:20", "18:21"), cause.replace("TargetException", "Error"),
                    cause.replace("Throwable", "String"), cause.replace("|GET|", "|FUNCTION|")):
            self.assertEqual(observe(bad)["status"], "report_error")
        for bad in (false_positive.replace("Registry", "Other"), false_positive.replace("11:26", "11:24"),
                    false_positive.replace("kotlin.String", "kotlin.Any"),
                    false_positive.replace("KOTLIN|", "UNKNOWN|"),
                    false_positive.replace("Unsupported", "Indexed").replace("unsupported=1", "unsupported=0")
                                  .replace("indexed=0", "indexed=1").replace("0.0%", "100.0%")):
            self.assertEqual(observe(bad)["status"], "report_error")
        none = ("info: reflekt compilation report: calls=0 constants=0 direct=0 standard=0 indexed=0 "
                "fallback=0 unsupported=0 supportedCoverage=n/a")
        self.assertEqual(observe(none)["values"]["REPORT.calls"], 0)
        self.assertEqual(observe("")["status"], "report_error")

    def test_portable_compilers_have_no_jvm_report(self):
        for profile in ("portable", "catalog", "portable-views", "js"):
            values = PROFILES[profile]
            self.assertEqual(observations(profile, values[-1], {values[0]: ""}, True)["status"], "ok")


class StoredWarningsTest(unittest.TestCase):
    def observe(self, text):
        empty = ("info: reflekt compilation report: calls=0 constants=0 direct=0 standard=0 "
                 "indexed=0 fallback=0 unsupported=0 supportedCoverage=n/a")
        return observations("stored", PROFILES["stored"][-1], {"StoredOwner": empty, "StoredQueries": text}, True)

    def test_warnings_belong_to_the_query_unit_and_member_category(self):
        labels = sorted(SAFE_SITES["stored"] + WARNINGS["stored"], key=lambda x: int(x.split(":")[0]))
        lines = ["info: reflekt compilation report: calls=11 constants=0 direct=0 standard=1 "
                 "indexed=10 fallback=0 unsupported=0 supportedCoverage=100.0%"]
        for i, label in enumerate(labels, 1):
            site, name = label.split()
            loc = f"StoredQueries.kt:{site}: info: reflekt"
            route = "Standard" if name == "name" else "Indexed"
            warning = label in WARNINGS["stored"]
            op = class_signature(name) if name in {"members", "typeParameters"} else binding_signature(name)
            lines.append(f"{loc} decision {i} {op} {route} risk={str(warning).lower()}")
            if warning:
                lines.append(f"{loc} REPORT: {name} (indexed operation may require JVM fallback)")
        text = "\n".join(lines) + "\n"
        self.assertEqual(len(self.observe(text)["values"]["REPORT.fallback"]), 6)
        for before, after in (
            ("StoredQueries.kt", "StoredOwner.kt"),
            ("13:29: info: reflekt REPORT", "24:36: info: reflekt REPORT"),
            ("declaredMemberExtensionProperties|1", "declaredMemberExtensionProperties|0"),
            ("declaredMemberFunctions|0", "declaredMemberProperties|1"),
        ):
            with self.subTest(before=before):
                self.assertIn(before, text)
                self.assertEqual(self.observe(text.replace(before, after))["status"], "report_error")


class ParentRowsTest(unittest.TestCase):
    def verify_rows(self, profile, consumer, producers, calls, required, substitutions):
        empty = ("info: reflekt compilation report: calls=0 constants=0 direct=0 standard=0 "
                 "indexed=0 fallback=0 unsupported=0 supportedCoverage=n/a")

        def observe(text):
            logs = {name: empty for name in producers}
            logs[consumer] = text
            return observations(profile, PROFILES[profile][-1], logs, True)

        sites = sorted(SAFE_SITES[profile] + required, key=lambda x: int(x.split(":")[0]))
        self.assertEqual(len(sites), calls)
        direct = 0 if producers else calls - len(required)
        lines = [f"info: reflekt compilation report: calls={calls} constants=0 direct={direct} standard=0 "
                 f"indexed={calls - direct} fallback=0 unsupported=0 supportedCoverage=100.0%"]
        for index, label in enumerate(sites, 1):
            site, name = label.split()
            loc = f"{consumer}.kt:{site}: info: reflekt"
            risk = str(label in required).lower()
            route = "Indexed" if producers or label in required else "Direct"
            signature = class_signature(name) if name in {"annotations", "constructors"} else binding_signature(name)
            lines.append(f"{loc} decision {index} {signature} {route} risk={risk}")
            if label in required:
                lines.append(f"{loc} REPORT: {name} (indexed operation may require JVM fallback)")
        text = "\n".join(lines) + "\n"
        self.assertEqual(observe(text)["values"]["REPORT.fallback"], required)
        self.assertEqual(WARNINGS[profile], required)
        # A lost warning counts only if the corresponding operation was still analyzed.
        quiet = "\n".join(line.replace("risk=true", "risk=false") for line in lines if "REPORT:" not in line)
        self.assertEqual(observe(quiet + "\n")["values"]["REPORT.fallback"], [])
        self.assertEqual(observe(quiet.rsplit("\n", 1)[0] + "\n")["status"], "report_error")
        for before, after in substitutions:
            with self.subTest(before=before):
                self.assertIn(before, text)
                self.assertEqual(observe(text.replace(before, after))["status"], "report_error")

    def test_source_rows_distinguish_direct_and_relayed_groups(self):
        required = ["35:31 memberFunctions", "40:34 memberProperties", "42:46 constructors"]
        self.assertEqual(PROFILES["local-rows"][-1], "source.parent-rows|[0, 4, 4]|[0, 1, 1]|1|true")
        self.assertIn("43:39 annotations", SAFE_SITES["local-rows"])
        self.verify_rows("local-rows", "LocalRows", (), 8, required, (
            ("LocalRows.kt", "RowQueries.kt"),
            ("annotations|0||kotlin.collections.List", "annotations|0||kotlin.collections.Collection"),
            ("constructors|0", "constructors|1"),
            ("35:31: info: reflekt REPORT", "34:30: info: reflekt REPORT"),
            ("declaredMemberFunctions|0", "memberFunctions|0"),
            ("memberProperties|1", "memberProperties|0"),
            ("38:34", "40:34"),
            ("risk=true", "risk=false"),
        ))

    def test_only_the_requested_incomplete_category_needs_a_public_warning(self):
        required = ["13:24 memberFunctions", "14:27 memberProperties", "19:27 memberFunctions", "22:29 memberProperties"]
        self.verify_rows("parent-rows", "RowQueries", ("RowOrigins", "RowChildren"), 12, required, (
            ("RowQueries.kt", "RowChildren.kt"),
            ("19:27: info: reflekt REPORT", "20:27: info: reflekt REPORT"),
            ("memberProperties|1", "memberProperties|0"),
            ("declaredMemberFunctions|0", "memberFunctions|0"),
            ("21:29: info: reflekt decision", "17:25: info: reflekt decision"),
            ("risk=true", "risk=false"),
        ))


class DslWarningsTest(unittest.TestCase):
    def observe(self, text):
        return observations("dsl-owners", PROFILES["dsl-owners"][-1], {"DslOwners": text}, True)

    def test_only_the_real_factory_accepts_a_dsl_signature(self):
        dsl = "DSL|io.heapy.reflekt.Reflekt|io.heapy.reflekt.Reflekt|FUNCTION|"
        factory = dsl + "createInstance|1||*|false"
        literal = dsl + "classOf|1||kotlin.reflect.KClass|false"
        extension = class_signature("createInstance")
        calls = [
            ("26:26", literal, "Direct"), ("26:43", extension, "Direct"),
            ("27:30", literal, "Standard"), ("27:47", extension, "Indexed"),
            ("28:43", extension, "Indexed"), ("29:25", literal, "Direct"),
            ("29:42", class_signature("constructors"), "Direct"),
            ("30:42", class_signature("isFinal"), "Indexed"), ("31:70", factory, "Direct"),
        ]
        lines = ["info: reflekt compilation report: calls=9 constants=0 direct=5 standard=1 "
                 "indexed=3 fallback=0 unsupported=0 supportedCoverage=100.0%"]
        for index, (site, operation, route) in enumerate(calls, 1):
            location = f"DslOwners.kt:{site}: info: reflekt"
            warning = route == "Indexed"
            lines.append(f"{location} decision {index} {operation} {route} risk={str(warning).lower()}")
            if warning:
                name = operation.split("|")[4]
                lines.append(f"{location} REPORT: {name} (indexed operation may require JVM fallback)")
        log = "\n".join(lines) + "\n"
        self.assertEqual(self.observe(log)["values"]["REPORT.fallback"],
                         ["27:47 createInstance", "28:43 createInstance", "30:42 isFinal"])
        for before, after in (
            (factory, extension), (extension, factory),
            ("26:26", "28:26"), ("27:47: info: reflekt REPORT", "26:43: info: reflekt REPORT"),
        ):
            with self.subTest(before=before):
                self.assertIn(before, log)
                self.assertEqual(self.observe(log.replace(before, after))["status"], "report_error")


def queries_log(omit=None):
    labels = sorted(SAFE_SITES["class-queries"] + WARNINGS["class-queries"])
    lines = ["info: reflekt compilation report: calls=17 constants=0 direct=0 standard=1 "
             "indexed=16 fallback=0 unsupported=0 supportedCoverage=100.0%"]
    for i, label in enumerate(labels, 1):
        site, name = label.split()
        loc = f"ClassQueries.kt:{site}: info: reflekt"
        route = "Standard" if name == "classifier" else "Indexed"
        warning = label in WARNINGS["class-queries"] and site != omit
        lines.append(f"{loc} decision {i} {class_signature(name)} {route} risk={str(warning).lower()}")
        if warning:
            lines.append(f"{loc} REPORT: {name} (indexed operation may require JVM fallback)")
    return "\n".join(lines) + "\n"


class ClassWarningsTest(unittest.TestCase):
    def observe(self, text):
        return observations("class-queries", PROFILES["class-queries"][-1], {"ClassQueries": text}, True)

    def test_package_private_parent_warnings_require_the_exact_public_call(self):
        def observe(text):
            return observations("parent-shapes", PROFILES["parent-shapes"][-1], {"ParentShapes": text}, True)

        lines = ["info: reflekt compilation report: calls=7 constants=0 direct=1 standard=3 "
                 "indexed=3 fallback=0 unsupported=0 supportedCoverage=100.0%"]
        calls = [
            ("13:63", "classifier", "Standard"), ("13:88", "simpleName", "Standard"),
            ("16:37", "supertypes", "Direct"), ("17:37", "allSupertypes", "Indexed"),
            ("18:34", "allSupertypes", "Indexed"), ("19:32", "allSuperclasses", "Indexed"),
            ("19:57", "simpleName", "Standard"),
        ]
        for n, (site, name, route) in enumerate(calls, 1):
            loc = f"ParentShapes.kt:{site}: info: reflekt"
            risky = site in {"17:37", "19:32"}
            lines.append(f"{loc} decision {n} {class_signature(name)} {route} risk={str(risky).lower()}")
            if risky:
                lines.append(f"{loc} REPORT: {name} (indexed operation may require JVM fallback)")
        text = "\n".join(lines)
        self.assertEqual(observe(text)["values"]["REPORT.fallback"], ["17:37 allSupertypes", "19:32 allSuperclasses"])
        moved = text.replace("17:37", "00:00").replace("18:34", "17:37").replace("00:00", "18:34")
        self.assertEqual(observe(moved)["values"]["REPORT.fallback"], ["18:34 allSupertypes", "19:32 allSuperclasses"])
        for bad in (text.replace("17:37: info: reflekt REPORT", "18:34: info: reflekt REPORT"),
                    text.replace("allSupertypes|0", "allSupertypes|1"),
                    text.replace("kotlin.reflect.full", "kotlin.reflect.KClass"),
                    text.replace("simpleName|0||kotlin.String", "simpleName|0||kotlin.Any"),
                    text.replace("13:63", "19:57")):
            self.assertEqual(observe(bad)["status"], "report_error")

    def test_generic_and_private_sites_need_warnings(self):
        normal = self.observe(queries_log())
        altered = self.observe(queries_log("37:26"))
        self.assertEqual(normal["values"]["REPORT.fallback"],
                         ["37:26 typeParameters", "39:26 supertypes", "46:23 primaryConstructor"])
        self.assertEqual(altered["values"]["REPORT.fallback"], ["39:26 supertypes", "46:23 primaryConstructor"])
        self.assertEqual(normal["values"]["application"], altered["values"]["application"])

    def test_wrong_extension_or_unexplained_public_warning_change_does_not_count(self):
        text = queries_log()
        for before, after in (
            ("KClassifier|GET|starProjectedType", "KClass|GET|starProjectedType"),
            ("FUNCTION|createInstance|1", "GET|createInstance|0"),
            ("primaryConstructor|1", "primaryConstructor|0"),
            ("39:26: info: reflekt REPORT", "38:24: info: reflekt REPORT"),
            ("37:26: info: reflekt REPORT", "37:26: info: ignored"),
        ):
            with self.subTest(before=before):
                self.assertIn(before, text)
                self.assertEqual(self.observe(text.replace(before, after))["status"], "report_error")


def bindings_log(extra=False):
    operations = [
        ("51:31", "declaredMemberProperties", 1), ("52:30", "declaredMemberExtensionProperties", 1),
        ("53:29", "declaredMembers", 0), ("54:28", "declaredMemberFunctions", 0),
        ("55:27", "declaredMemberFunctions", 0), ("56:39", "declaredMemberFunctions", 0),
        ("57:30", "declaredMemberProperties", 1),
    ]
    lines = ["info: reflekt compilation report: calls=8 constants=0 direct=1 standard=1 "
             "indexed=6 fallback=0 unsupported=0 supportedCoverage=100.0%",
             "Bindings.kt:47:69: info: reflekt decision 1 KOTLIN|kotlin.reflect.KCallable|kotlin.reflect.KCallable|"
             "GET|name|0||kotlin.String|false Standard risk=false"]
    for i, (loc, name, count) in enumerate(operations, 2):
        site = f"Bindings.kt:{loc}: info: reflekt"
        route = "Direct" if i == 3 else "Indexed"
        warning = i == 8 or extra and i == 2
        lines.append(f"{site} decision {i} KOTLIN|kotlin.reflect.full|kotlin.reflect.KClass|GET|{name}|{count}||"
                     f"kotlin.collections.Collection|false {route} risk={str(warning).lower()}")
        if warning:
            lines.append(f"{site} REPORT: {name} (indexed operation may require JVM fallback)")
    return "\n".join(lines) + "\n"


class ReifiedWarningsTest(unittest.TestCase):
    def observe(self, text):
        return observations("reified", PROFILES["reified"][-1], {"GenericAccess": text}, True)

    def test_generic_property_requires_its_own_warning_and_exact_type_parameter_signatures(self):
        risky = WARNINGS["reified"]
        self.assertEqual(len(risky), 8)
        self.assertEqual(risky[0], "23:39 declaredMemberExtensionProperties")
        sites = risky + SAFE_SITES["reified"]
        self.assertEqual(len(sites), 17)
        operations = {
            "simpleName": class_signature("simpleName"),
            "isReified": "KOTLIN|kotlin.reflect.KTypeParameter|kotlin.reflect.KTypeParameter|GET|isReified|0||kotlin.Boolean|false",
            "call": "KOTLIN|kotlin.reflect.KCallable|kotlin.reflect.KCallable|FUNCTION|call|0|kotlin.Array...|*|false",
        }
        for name in ("typeParameters", "parameters"):
            operations[name] = f"KOTLIN|kotlin.reflect.KCallable|kotlin.reflect.KCallable|GET|{name}|0||kotlin.collections.List|false"

        def log(warnings):
            lines = ["info: reflekt compilation report: calls=17 constants=0 direct=0 standard=0 "
                     "indexed=17 fallback=0 unsupported=0 supportedCoverage=100.0%"]
            for number, label in enumerate(sites, 1):
                position, name = label.split()
                call = operations.get(name, binding_signature(name))
                prefix = f"GenericAccess.kt:{position}: info: reflekt"
                lines.append(f"{prefix} decision {number} {call} Indexed risk={str(label in warnings).lower()}")
                if label in warnings:
                    lines.append(f"{prefix} REPORT: {name} (indexed operation may require JVM fallback)")
            return "\n".join(lines) + "\n"

        text = log(risky)
        self.assertEqual(self.observe(text)["values"]["REPORT.fallback"], risky)
        self.assertEqual(self.observe(log(risky[1:]))["values"]["REPORT.fallback"], risky[1:])
        for before, after in (("23:39: info: reflekt REPORT", "25:36: info: reflekt REPORT"),
                              ("KTypeParameter|GET|isReified", "KType|GET|isReified"),
                              ("KCallable|GET|typeParameters", "KClass|GET|typeParameters"),
                              ("call|0|kotlin.Array...", "call|0|kotlin.Array")):
            with self.subTest(before=before):
                self.assertIn(before, text)
                self.assertEqual(self.observe(text.replace(before, after))["status"], "report_error")


class BindingWarningsTest(unittest.TestCase):
    def observe(self, text):
        return observations("bindings", PROFILES["bindings"][-1], {"Bindings": text}, True)

    def test_only_real_owner_bound_fallback_changes_are_visible(self):
        normal = self.observe(bindings_log())
        altered = self.observe(bindings_log(True))
        self.assertEqual(normal["values"]["REPORT.fallback"], ["57:30 declaredMemberProperties"])
        self.assertEqual(altered["values"]["REPORT.fallback"],
                         ["51:31 declaredMemberProperties", "57:30 declaredMemberProperties"])
        self.assertEqual(normal["values"]["application"], altered["values"]["application"])

    def test_wrong_owner_arity_source_or_missing_warning_does_not_count(self):
        log = bindings_log(True)
        for before, after in (
            ("reflect.KClass|GET", "reflect.KFunction|GET"),
            ("declaredMemberProperties|1", "declaredMemberProperties|0"),
            ("51:31", "57:30"),
            ("51:31: info: reflekt REPORT", "51:31: warning: other"),
        ):
            with self.subTest(before=before):
                self.assertEqual(self.observe(log.replace(before, after))["status"], "report_error")


def repeated_class_queries(file, call, sites, risks=()):
    lines = [f"info: reflekt compilation report: calls={len(sites)} constants=0 direct={len(sites)-len(risks)} "
             f"standard=0 indexed={len(risks)} fallback=0 unsupported=0 supportedCoverage=100.0%"]
    for index, site in enumerate(sites, 1):
        prefix = f"{file}.kt:{site}: info: reflekt"
        route = "Indexed risk=true" if site in risks else "Direct risk=false"
        lines.append(f"{prefix} decision {index} {class_signature(call)} {route}")
        if site in risks:
            lines.append(f"{prefix} REPORT: {call} (indexed operation may require JVM fallback)")
    return "\n".join(lines)


class ForeignDefaultReports(unittest.TestCase):
    def test_explicit_and_implicit_class_literals_are_checked_separately(self):
        def observe(text):
            return observations("foreign-defaults", PROFILES["foreign-defaults"][-1], {"ForeignReaders": text}, True)

        positions = ["14:33", "15:36", "16:33", "17:30", "18:34"]
        hidden = repeated_class_queries("ForeignReaders", "annotations", positions, {"14:33", "17:30"})
        supplied = repeated_class_queries("ForeignReaders", "annotations", positions, {"15:36", "18:34"})
        self.assertEqual(observe(hidden)["values"]["REPORT.fallback"], ["14:33 annotations", "17:30 annotations"])
        self.assertEqual(observe(supplied)["values"]["REPORT.fallback"], ["15:36 annotations", "18:34 annotations"])
        for bad in (hidden.replace("14:33: info: reflekt REPORT", "15:36: info: reflekt REPORT"),
                    hidden.replace("17:30", "18:34"), supplied.replace("annotations|0", "annotations|1"),
                    supplied.replace("KClass", "KType"), supplied.replace("kotlin.collections.List", "kotlin.String")):
            self.assertEqual(observe(bad)["status"], "report_error")


class FactoryReports(unittest.TestCase):
    def test_rejected_constructors_keep_warnings_at_the_original_binary_calls(self):
        def observe(text):
            return observations("rejections", PROFILES["rejections"][-1], {"RejectedConstructors": text}, True)

        sites = ["13:48", "14:46", "15:50", "16:42", "18:40"]
        log = repeated_class_queries("RejectedConstructors", "createInstance", sites, {"13:48", "14:46"})
        self.assertEqual(observe(log)["values"]["REPORT.fallback"], ["13:48 createInstance", "14:46 createInstance"])
        for bad in (log.replace("14:46: info: reflekt REPORT", "15:50: info: reflekt REPORT"),
                    log.replace("14:46", "13:48"), log.replace("createInstance|1", "createInstance|0"),
                    repeated_class_queries("RejectedConstructors", "createInstance", sites[:-1])):
            self.assertEqual(observe(bad)["status"], "report_error")

    def test_java_factories_are_independent_even_on_the_same_owner(self):
        def observe(text):
            return observations("jvm-factories", PROFILES["jvm-factories"][-1], {"JavaFactories": text}, True)

        sites = ["9:48", "10:49", "11:41", "12:30", "13:40", "14:39", "16:30"]
        clean = repeated_class_queries("JavaFactories", "createInstance", sites)
        warning = repeated_class_queries("JavaFactories", "createInstance", sites, {"10:49"})
        self.assertEqual(observe(clean)["values"]["REPORT.fallback"], [])
        self.assertEqual(observe(warning)["values"]["REPORT.fallback"], ["10:49 createInstance"])
        competing = repeated_class_queries("JavaFactories", "createInstance", sites, {"16:30"})
        self.assertEqual(observe(competing)["values"]["REPORT.fallback"], ["16:30 createInstance"])
        moved = competing.replace("16:30: info: reflekt REPORT", "14:39: info: reflekt REPORT")
        self.assertEqual(observe(moved)["status"], "report_error")
        for bad in (warning.replace("10:49: info: reflekt REPORT", "9:48: info: reflekt REPORT"),
                    clean.replace("12:30", "13:40"), repeated_class_queries("JavaFactories", "createInstance", sites[:-1]),
                    clean.replace("10:49", "9:48"), clean.replace("createInstance|1", "createInstance|0"),
                    clean.replace("kotlin.reflect.full", "io.heapy.reflekt.Reflekt"),
                    clean.replace("FUNCTION|createInstance", "GET|createInstance")):
            self.assertEqual(observe(bad)["status"], "report_error")


class ColumnReports(unittest.TestCase):
    def test_a_fallback_must_refer_to_the_same_annotation_read_and_signature(self):
        def observe(text):
            empty = ("info: reflekt compilation report: calls=0 constants=0 direct=0 standard=0 "
                     "indexed=0 fallback=0 unsupported=0 supportedCoverage=n/a")
            return observations("columns", PROFILES["columns"][-1], {"Columns": empty, "ColumnQueries": text}, True)

        def log(risky=None):
            sites = ["13:35", "14:32", "15:32"]
            warnings = {sites[risky - 1]} if risky else set()
            return repeated_class_queries("ColumnQueries", "annotations", sites, warnings)

        self.assertEqual(observe(log())["values"]["REPORT.fallback"], [])
        self.assertEqual(observe(log(2))["values"]["REPORT.fallback"], ["14:32 annotations"])
        for bad in (log(2).replace("14:32: info: reflekt REPORT", "15:32: info: reflekt REPORT"),
                    log().replace("13:35", "15:32"), log().replace("KClass", "KType"),
                    log().replace("annotations|0", "annotations|1"), log().replace("List|false", "Collection|false")):
            self.assertEqual(observe(bad)["status"], "report_error")


class CompatibilityReports(unittest.TestCase):
    def test_external_parents_singletons_and_visibility_have_distinct_warning_sites(self):
        def observe(text):
            return observations("compatibility", PROFILES["compatibility"][-1], {"Compatibility": text}, True)

        def log(risky=None):
            count = int(risky is not None)
            constant = int(risky is not None and risky > 8)
            lines = [f"info: reflekt compilation report: calls=12 constants={4-constant} direct={5-count+constant} standard=3 "
                     f"indexed={count} fallback=0 unsupported=0 supportedCoverage=100.0%"]
            sites = ["21:26 objectInstance", "22:29 companionObject", "23:30 companionObjectInstance",
                     "24:33 allSuperclasses", "25:28 allSupertypes", "26:24 typeOf", "27:24 typeOf", "28:24 typeOf",
                     "38:21 visibility", "39:29 visibility", "40:26 visibility", "41:23 visibility"]
            for n, label in enumerate(sites, 1):
                site, call = label.split()
                prefix = f"Compatibility.kt:{site}: info: reflekt"
                signature, route = class_signature(call), "Direct risk=false"
                if call == "typeOf":
                    signature = "KOTLIN|kotlin.reflect||FUNCTION|typeOf|1||kotlin.reflect.KType|false"
                    route = "Standard risk=false"
                if call == "visibility":
                    route = "Constant risk=false"
                if n == risky:
                    route = "Indexed risk=true"
                lines.append(f"{prefix} decision {n} {signature} {route}")
                if n == risky:
                    lines.append(f"{prefix} REPORT: {call} (indexed operation may require JVM fallback)")
            return "\n".join(lines)

        self.assertEqual(observe(log())["values"]["REPORT.fallback"], [])
        self.assertEqual(observe(log(2))["values"]["REPORT.fallback"], ["22:29 companionObject"])
        self.assertEqual(observe(log(11))["values"]["REPORT.fallback"], ["40:26 visibility"])
        for bad in (log(2).replace("22:29: info: reflekt REPORT", "23:30: info: reflekt REPORT"),
                    log(11).replace("40:26: info: reflekt REPORT", "41:23: info: reflekt REPORT"),
                    log().replace("visibility|0||kotlin.reflect.KVisibility", "visibility|0||kotlin.String"),
                    log().replace("26:24", "27:24"), log().replace("allSuperclasses", "allSupertypes"),
                    log().replace("typeOf|1", "typeOf|0"), log().replace("objectInstance|0", "objectInstance|1"),
                    log().replace("companionObjectInstance|0||kotlin.Any", "companionObjectInstance|0||kotlin.String")):
            self.assertEqual(observe(bad)["status"], "report_error")


class DerivationReports(unittest.TestCase):
    def test_only_replaceable_ancestors_request_a_fallback(self):
        def observe(text):
            return observations("derivations", PROFILES["derivations"][-1], {"Derivations": text}, True)

        def log(risks):
            lines = [f"info: reflekt compilation report: calls=12 constants=0 direct={6-len(risks)} standard=6 "
                     f"indexed={len(risks)} fallback=0 unsupported=0 supportedCoverage=100.0%"]
            labels = ["18:33 memberProperties", "18:59 name", "19:27 declaredMemberProperties", "19:61 name",
                      "20:29 memberProperties", "20:55 name", "21:31 memberProperties", "21:57 name",
                      "22:32 memberFunctions", "22:57 name", "23:32 memberProperties", "23:58 name"]
            for n, label in enumerate(labels, 1):
                site, call = label.split()
                prefix = f"Derivations.kt:{site}: info: reflekt"
                route = "Standard risk=false" if call == "name" else "Direct risk=false"
                if n in risks:
                    route = "Indexed risk=true"
                lines.append(f"{prefix} decision {n} {binding_signature(call)} {route}")
                if n in risks:
                    lines.append(f"{prefix} REPORT: {call} (indexed operation may require JVM fallback)")
            return "\n".join(lines)

        expected = ["18:33 memberProperties", "20:29 memberProperties", "23:32 memberProperties"]
        self.assertEqual(observe(log({1, 5, 11}))["values"]["REPORT.fallback"], expected)
        self.assertEqual(observe(log({7}))["values"]["REPORT.fallback"], ["21:31 memberProperties"])
        for bad in (log({1}).replace("18:33: info: reflekt REPORT", "20:29: info: reflekt REPORT"),
                    log(set()).replace("18:33", "21:31"), log(set()).replace("memberProperties|1", "memberProperties|0"),
                    log(set()).replace("memberFunctions|0", "memberFunctions|1"),
                    log(set()).replace("GET|name|0||kotlin.String", "GET|name|0||kotlin.Any")):
            self.assertEqual(observe(bad)["status"], "report_error")


if __name__ == "__main__":
    unittest.main()
