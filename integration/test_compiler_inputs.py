import os
from pathlib import Path
import tempfile
import unittest

import compiler_audit as audit
import compiler_profile_diagnostics as reports
import compiler_profile_evidence as evidence
import compiler_profile_inputs as profiles
from compiler_profile_routes import passes


class CompilerInputTest(unittest.TestCase):
    def commands(self, name, unit=None):
        commands = []
        cp = dict(runtime="runtime", dsl="dsl", full="full", compiler="K2", lite="lite", bridge="bridge")

        def launch(command, log, timeout):
            commands.append(command)
            return 0

        src = profiles.FIXTURES / ((unit or profiles.PROFILES[name][0]) + ".kt")
        with tempfile.TemporaryDirectory() as work:
            for plugin in (None, "plugin.jar"):
                audit.compile_source(cp, src, Path(work), "unused", plugin=plugin, profile=name, launch=launch)
        return commands

    def test_internal_paths_freezes_the_binary_hierarchy_before_running_the_consumer(self):
        name = "internal-paths"
        self.assertEqual(passes(name), 1)
        self.assertNotIn(name, profiles.PARTIAL)
        self.assertIn(name, profiles.INDEXED_LIBRARIES)
        root = Path("frozen")
        self.assertEqual(profiles.dependencies(root, name), [root / "InternalParent-indexed"])
        included = profiles.INCLUDES[name].split("|")
        self.assertIn("boundary.Leaf", included)
        self.assertNotIn("boundary.Branch", included)
        self.assertNotIn("boundary.Fields", included)
        pinned = profiles.source_hashes()
        for source in ("InternalParent.kt", "InternalPaths.java"):
            self.assertIn("integration/binary-members/" + source, pinned)
        for command in self.commands(name):
            self.assertEqual(command[-1], profiles.FIXTURES / "InternalQueries.kt")
            self.assertNotIn(profiles.LIBRARIES[name], command)
            self.assertNotIn(profiles.JAVA_LIBRARIES[name], command)

    def test_java_array_projections_are_checked_without_fallback_on_both_sides_of_the_signature(self):
        name = "java-arrays"
        self.assertIn(name, profiles.INDEXED_LIBRARIES)
        self.assertNotIn(name, profiles.PARTIAL)
        self.assertEqual(passes(name), 1)
        self.assertEqual(profiles.dependencies(Path("bundle"), name), [Path("bundle/KotlinArrays-indexed")])
        hashes = profiles.source_hashes()
        for source in ("KotlinArrays.kt", "ArrayParent.java"):
            self.assertIn("integration/binary-members/" + source, hashes)
        expected = profiles.PROFILES[name][-1]
        self.assertEqual(expected.split("|")[1:3], ["true:true:=:=,=,=,==,==,+=,+,-,=,=,=,+="] * 2)
        self.assertEqual(expected.split("|")[3], "true:true:=:=,=,=,==+,==,+=+,++,-+,=+,=+,=+,+=+")
        self.assertEqual(expected.split("|")[4], "true:true:=:=,=,=,==-,==,+=-,+-,--,=-,=-,=-,+=-")
        self.assertEqual(expected.split("|")[5:], ["==,+=", "=,==,=="])
        for changed in (expected.replace("==+", "+++"), expected.replace("++,-+", "==,-="),
                        expected.replace("|==,+=", "|=+,++"), expected.replace("|=,==,==", "|+,==,++"),
                        expected.replace("|=,==,==", "|=,=+,=="),
                        expected.replace(":=:", ":-:"), expected.replace("=-,=-,=-", "--,+-,+-"),
                        expected.replace("=,=,=", "=/+,=,="), expected.replace("true:true", "true:false")):
            self.assertNotEqual(audit.sample(changed, expected), expected)
        contract = reports.observations(name)
        self.assertEqual(contract["REPORT.calls"], 16)
        self.assertEqual(len(contract["REPORT.fallback"]), 8)
        self.assertEqual(contract["REPORT.fallback"][-2:], [
            "61:25 members (indexed operation may require JVM fallback)",
            "64:16 returnType (indexed operation may require JVM fallback)",
        ])

    def test_command_registry_retains_inherited_and_inline_defaults_as_value_parameters(self):
        name = "actions"
        self.assertNotIn(name, profiles.PARTIAL)
        expected = profiles.PROFILES[name][-1]
        _, methods, parameters, extensions, fields, primary = expected.split("|")
        self.assertIn("accept:PUBLIC:[open]", methods)
        self.assertIn("retry:PUBLIC:[final]", methods)
        self.assertNotIn("inherited", methods)
        self.assertEqual(parameters, "[retry:true:false, id:false:false, id:false:false, priority:true:false, "
                                     "labels:false:true, start:true:false, limit:true:false, block:false:false]")
        self.assertEqual((extensions, primary), ("[route]", "[key]"))
        self.assertIn("tag:false:true", fields)
        for key in ("retry", "start", "limit"):
            for value in ("", f"{key}:false:false, "):
                changed = expected.replace(f"{key}:true:false, ", value)
                self.assertNotEqual(audit.sample(changed, expected), expected)
        contract = reports.observations(name)
        self.assertEqual(contract["REPORT.calls"], 27)
        self.assertEqual(len(contract["REPORT.fallback"]), 18)
        self.assertEqual([warning.split()[0] for warning in contract["REPORT.fallback"]
                          if " parameters " in warning], ["56:45", "61:45"])

    def test_static_lookup_initializes_its_owner_on_rejection_before_a_successful_retry(self):
        name = "defaults"
        self.assertEqual(passes(name), 1)
        contract = reports.observations(name)
        self.assertEqual(contract["REPORT.calls"], 11)
        self.assertEqual(contract["REPORT.fallback"], [f"{site} ({reports.INDEXED_REASON})" for site in (
            "43:24 staticFunctions", "44:43 call", "45:48 call", "46:23 staticProperties", "60:23 staticFunctions",
        )])
        expected = profiles.PROFILES[name][-1]
        self.assertEqual(expected.rsplit("|", 1)[1], "[]:[MAIL, PICKUP]:MAIL:[MAIL, PICKUP]")
        for event in ("[]", "[MAIL]", "[MAIL, PICKUP, accepted:MAIL]"):
            observed = expected.replace(":[MAIL, PICKUP]:", f":{event}:")
            self.assertNotEqual(observed, expected)
            self.assertEqual(audit.sample(observed, expected), observed)

    def test_static_calls_order_argument_reads_annotation_loading_and_bodies(self):
        name = "static-orders"
        self.assertNotIn(name, profiles.PARTIAL)
        self.assertEqual(passes(name), 1)
        self.assertEqual(reports.observations(name), {
            "REPORT.calls": 5,
            "REPORT.fallback": [f"{site} {call} (indexed operation may require JVM fallback)"
                                for site, call in [("43:24", "parameters"), ("45:25", "callBy"),
                                                   ("60:16", "call"), ("66:24", "call")]],
        })
        expected = profiles.PROFILES[name][-1]
        self.assertEqual(expected.split("|"), [
            "orders", "[]:pen:[has, get, sale, item]", "[]:pen/null:[has, get, has, coupon, quote]",
            "[]:pen/2/3:[ship, has, get, has, has, reserve]", "[]:rejected:[]:7:[load, receipt]",
        ])
        for change in (expected.replace("sale, ", ""), expected.replace("has, coupon", "coupon, has"),
                       expected.replace("ship, has", "has, ship"), expected.replace("pen/2/3", "pen/0/0"),
                       expected.replace("rejected:[]", "rejected:[load]"), expected.replace("rejected", "accepted"),
                       expected.replace("[load, receipt]", "[load, receipt, receipt]")):
            self.assertNotEqual(change, expected)
            self.assertEqual(audit.sample(change, expected), change)

    def test_companion_lookup_reads_private_siblings_until_the_first_match(self):
        name = "store-providers"
        self.assertNotIn(name, profiles.PARTIAL)
        self.assertEqual(passes(name), 1)
        self.assertEqual(reports.observations(name), {
            "REPORT.calls": 5,
            "REPORT.fallback": [f"{site} {call} (indexed operation may require JVM fallback)"
                                for site, call in [("37:46", "companionObject"), ("38:46", "companionObjectInstance")]],
        })
        expected = profiles.PROFILES[name][-1]
        self.assertEqual(expected.split("|"), [
            "stores", "Registry:[]", "Main:[west, local]", "true:[west, local]",
            "true:[west, local, late]", "null:[west, local, late, hidden, disk]",
        ])
        for change in (expected.replace("west, local", "late, local"), expected.replace("Main:", "null:"),
                       expected.replace("true:[west, local]", "false:[west, local]"), expected.replace(", hidden", "")):
            self.assertEqual(audit.sample(change, expected), change)

    def test_unindexed_generic_parents_keep_receiver_markers_and_projections(self):
        name = "channels"
        self.assertIn(name, profiles.PARTIAL)
        self.assertEqual(profiles.INCLUDES[name], "boundary.Sentinel")
        self.assertEqual(passes(name), 1)
        self.assertEqual(reports.observations(name), {
            "REPORT.calls": 14,
            "REPORT.fallback": ["20:10 hasAnnotation (indexed operation may require JVM fallback)"],
        })
        expected = profiles.PROFILES[name][-1]
        self.assertEqual(expected.split("|"), [
            "channels", "[Any, Group, Slot]", "INVARIANT:false:receiver", "INVARIANT:false:plain",
            "OUT:true:receiver", "OUT:true:receiver",
        ])
        for change in (expected.replace("Any, Group, Slot", "Group"), expected.replace("receiver", "plain"),
                       expected.replace("OUT:true:", "INVARIANT:true:"), expected.replace("OUT:true:", "OUT:false:")):
            self.assertEqual(audit.sample(change, expected), change)

    def test_bound_getter_visits_type_arguments_on_both_parent_paths(self):
        name = "stock"
        self.assertNotIn(name, profiles.PARTIAL)
        self.assertEqual(passes(name), 1)
        self.assertEqual(reports.observations(name), {
            "REPORT.calls": 14,
            "REPORT.fallback": [f"{site} {call} (indexed operation may require JVM fallback)"
                                for site, call in [("28:30", "getter"), ("28:37", "parameters"),
                                                   ("29:27", "getter"), ("29:34", "parameters"),
                                                   ("30:38", "getter"), ("30:45", "parameters"),
                                                   ("34:28", "getter"), ("34:35", "parameters"),
                                                   ("35:30", "getter"), ("35:37", "parameters")]],
        })
        expected = profiles.PROFILES[name][-1]
        self.assertEqual(expected.split("|"), [
            "stock", "7:3:[]", "0:[weight]", "0:[weight, zone]", "0:[weight, zone]",
            "4:5:[weight, zone]", "0:[weight, zone, shape]", "0:[weight, zone, shape, grade]",
        ])
        for change in (expected.replace("7:3:[]", "7:3:[weight]"), expected.replace("0:[weight]", "0:[]"),
                       expected.replace("weight, zone", "weight"), expected.replace("0:", "1:"),
                       expected.replace(", shape", ""), expected.replace(", grade", "")):
            self.assertEqual(audit.sample(change, expected), change)

    def test_class_discovery_separates_header_hierarchy_and_companion_initialization(self):
        name = "service-discovery"
        self.assertNotIn(name, profiles.PARTIAL)
        self.assertEqual(passes(name), 1)
        self.assertEqual(reports.observations(name), {
            "REPORT.calls": 10,
            "REPORT.fallback": [f"{site} {call} (indexed operation may require JVM fallback)"
                                for site, call in [("38:46", "members"), ("39:44", "createInstance")]],
        })
        expected = profiles.PROFILES[name][-1]
        self.assertEqual(expected.split("|"), [
            "service", "Mail:true:[]", "true:[module, base]", "[send]:[module, base, capability]",
            "Companion:[module, base, capability, factory]", "Inbox:[module, base, capability, factory, channel, instance]",
        ])
        for change in (expected.replace("true:[]", "true:[module]"), expected.replace("module, base]", "base]"),
                       expected.replace("[send]", "[]"), expected.replace("capability, factory]", "capability]"),
                       expected.replace("channel, instance", "instance, channel")):
            self.assertEqual(audit.sample(change, expected), change)

    def test_bare_argument_triggers_earlier_parameter_annotations_in_declaration_order(self):
        name = "post-arguments"
        self.assertNotIn(name, profiles.PARTIAL)
        self.assertEqual(passes(name), 1)
        self.assertEqual(reports.observations(name), {
            "REPORT.calls": 6,
            "REPORT.fallback": [f"{site} {call} (indexed operation may require JVM fallback)"
                                for site, call in [("19:24", "parameters"), ("21:24", "call"), ("27:28", "callBy")]],
        })
        expected = profiles.PROFILES[name][-1]
        self.assertEqual(expected, "post|[]|one/4/true:[post]|0:[post, gate, seal]|[OPEN]:[GOLD]|"
                                   "two/1/false:[post, gate, seal, post]")
        for change in (expected.replace("[]", "[gate]"), expected.replace("gate, seal", "seal, gate", 1),
                       expected.replace("0:[post, gate, seal]", "0:[post]"), expected.replace("two/1", "two/0")):
            self.assertEqual(audit.sample(change, expected), change)

    def test_binary_getter_marker_scans_fields_once_without_exposing_field_annotations(self):
        name = "batch-fields"
        self.assertNotIn(name, profiles.PARTIAL)
        self.assertEqual(passes(name), 1)
        self.assertEqual(reports.observations(name), {
            "REPORT.calls": 9,
            "REPORT.fallback": [f"{site} {call} (indexed operation may require JVM fallback)"
                                for site, call in [("23:46", "getter"), ("23:53", "annotations"), ("24:23", "getter"),
                                                   ("24:30", "annotations"), ("26:31", "annotations"),
                                                   ("27:31", "getter"), ("27:38", "annotations")]],
        })
        expected = profiles.PROFILES[name][-1]
        self.assertEqual(expected, "batch|5:0:[]|0:[arrival, shelf]|0:0:6:[arrival, shelf]")
        for change in (expected.replace("5:0:[]", "5:0:[arrival, shelf]"),
                       expected.replace("[arrival, shelf]", "[]", 1),
                       expected.replace("[arrival, shelf]", "[shelf, arrival]"),
                       expected.replace("0:0:6", "1:0:6")):
            self.assertEqual(audit.sample(change, expected), change)

    def test_bound_accessors_observe_when_related_member_annotations_load(self):
        name = "mail-annotations"
        self.assertNotIn(name, profiles.PARTIAL)
        self.assertEqual(passes(name), 1)
        report = reports.observations(name)
        self.assertEqual(report["REPORT.calls"], 18)
        self.assertEqual(len(report["REPORT.fallback"]), 11)
        expected = profiles.PROFILES[name][-1]
        self.assertEqual(expected.split("|"), [
            "mail", "OK:3:[]", "[read]:[method, constructor]", "[write]:[method, constructor, input]",
            "old:[SEND]:[STAR]:[method, constructor, input]",
        ])
        for change in (expected.replace("3:[]", "3:[method]"),
                       expected.replace("[method, constructor]", "[]"),
                       expected.replace("[write]:[method, constructor, input]", "[write]:[method, constructor]"),
                       expected.replace("[STAR]", "[]")):
            self.assertEqual(audit.sample(change, expected), change)

    def test_mutable_property_set_may_be_empty_but_the_observation_must_be_complete(self):
        from compiler_profile_grade import witness

        name = "access-grants"
        expected = profiles.PROFILES[name][-1]
        self.assertEqual(profiles.dependencies(Path("fixture"), name), [Path("fixture/PublishedDirectory-external")])
        self.assertEqual(expected.count("|"), 2)
        self.assertEqual(expected.split("|")[-1], "[PUBLIC, PRIVATE]:[]")
        contract = reports.observations(name)
        self.assertEqual(contract["REPORT.calls"], 12)
        self.assertEqual([line.split(" (")[0] for line in contract["REPORT.fallback"]][-2:],
                         ["44:74 constructors", "45:40 visibility"])
        for label in ("computed", "hidden", "limited", "stored"):
            self.assertEqual(expected.count(label + ":"), 1)
        for change in ("settings.access|[]|[PUBLIC, PRIVATE]:[]", expected.replace("PGS", "---", 1),
                       expected.replace("PRIVATE", "PUBLIC", 1), expected.replace("[PUBLIC, PRIVATE]", "[PUBLIC, PUBLIC]"),
                       expected.replace("[PUBLIC, PRIVATE]", "[PROTECTED, PRIVATE]"),
                       expected.replace(":[]", ":[region]")):
            response = audit.observations(name, change, {}, False)["values"]["application"]
            self.assertEqual(response, change)
            trial = dict(status="value_change", witnesses={"application": [expected, response]})
            self.assertEqual(witness(name, trial), "application")
        for invalid in ("settings.access|", "settings.access|[]", "settings.access|[]|",
                        "settings.access|[]|[]|[]", "settings.access|[]\n" + expected):
            with self.assertRaises(audit.SampleError):
                audit.sample(invalid, expected)

    def test_revocation_observes_success_after_access_is_removed_and_both_user_side_effects(self):
        from compiler_profile_grade import witness

        name = "revoked-defaults"
        self.assertIn(name, profiles.PARTIAL)
        expected = "revoke|false:true:false|9|rejected|[fee, change]"
        self.assertEqual(profiles.PROFILES[name][-1], expected)
        for change in ("revoke|false:true:false|9|9|[fee, change, fee, change]",
                       expected.replace("change]", "change, fee]"), expected.replace("true:false", "true:true")):
            response = audit.observations(name, change, {}, False)["values"]["application"]
            self.assertEqual(response, change)
            trial = dict(status="value_change", witnesses={"application": [expected, response]})
            self.assertEqual(witness(name, trial), "application")
        denied = expected.replace("|9|", "|rejected|")
        self.assertIsNone(witness(name, dict(status="value_change", witnesses={"application": [expected, denied]})))
        contract = reports.observations(name)
        self.assertEqual(contract["REPORT.calls"], 10)
        self.assertEqual([site.partition(" (")[0] for site in contract["REPORT.fallback"]], [
            "17:33 declaredMemberFunctions", "18:39 parameters", "20:25 isAccessible", "21:12 isAccessible",
            "22:24 callBy", "23:26 isAccessible", "24:12 isAccessible", "25:24 isAccessible", "29:16 callBy",
            "33:23 cause",
        ])

    def test_delivery_observes_default_results_and_class_initialization_independently(self):
        from compiler_profile_grade import witness

        name = "delivery-draft"
        self.assertNotIn(name, profiles.PARTIAL)
        expected = "draft|[S/SL/SLT/SLTM, -/-L/-LT/B, S/A/-/-M, -/A/-/B]|CS!LTM.LT.S!M.."
        self.assertEqual(profiles.PROFILES[name][-1], expected)
        for change in (expected.replace("CS!", "S!C"), expected.replace("S/SL/SLT/SLTM", "S/SL/?/?"),
                       expected.replace("-/-L", "S/SL"), expected.replace("LT.", "LTT.")):
            response = audit.observations(name, change, {}, False)["values"]["application"]
            self.assertEqual(response, change)
            trial = dict(status="value_change", witnesses={"application": [expected, response]})
            self.assertEqual(witness(name, trial), "application")
        contract = reports.observations(name)
        self.assertEqual(contract["REPORT.calls"], 7)
        self.assertEqual([site.partition(" (")[0] for site in contract["REPORT.fallback"]],
                         ["35:30 parameters", "36:37 parameters", "41:70 callBy", "44:14 callBy"])

    def test_ledger_observes_rejections_before_valid_widened_and_omitted_arguments(self):
        from compiler_profile_grade import witness

        name = "ledger-totals"
        self.assertNotIn(name, profiles.PARTIAL)
        expected = "ledger|[]|41|42|50|saved:7.0|[3:2, 4:1, 5:0, saved]"
        self.assertEqual(profiles.PROFILES[name][-1], expected)
        accepted = "ledger|[missing, accepted]|41|42|50|saved:7.0|[missing, accepted, 3:2, 4:1, 5:0, saved]"
        for change in (accepted, expected.replace("|50|", "|51|"), expected.replace("4:1, 5:0", "5:0, 4:1")):
            response = audit.observations(name, change, {}, False)["values"]["application"]
            self.assertEqual(response, change)
            trial = dict(status="value_change", witnesses={"application": [expected, response]})
            self.assertEqual(witness(name, trial), "application")
        contract = reports.observations(name)
        self.assertEqual(contract["REPORT.calls"], 5)
        self.assertEqual([site.partition(" (")[0] for site in contract["REPORT.fallback"]],
                         ["44:25 call", "45:23 parameters", "46:25 callBy"])

    def test_missing_constructor_argument_reads_nested_types_before_a_valid_default_call(self):
        profile = "manifests"
        self.assertNotIn(profile, profiles.PARTIAL)
        expected = profiles.PROFILES[profile][-1]
        self.assertEqual(expected.split("|"), [
            "manifests", "[false, true]:[]", "[label]", "1:[label, count, shipment]",
            "[label, count, shipment, address]", "0:[label, count, shipment, address, transfer]",
        ])
        self.assertEqual(reports.observations(profile), {
            "REPORT.calls": 7,
            "REPORT.fallback": [f"{site} {call} (indexed operation may require JVM fallback)"
                                for site, call in [("23:22", "parameters"), ("26:14", "callBy"),
                                                   ("32:23", "callBy"), ("36:14", "callBy"),
                                                   ("42:23", "callBy"), ("42:41", "parameters")]],
        })
        for change in (expected.replace("[label]", "[]"), expected.replace("label, count", "count, label"),
                       expected.replace("address, ", ""), expected.replace("1:[", "0:[")):
            self.assertEqual(audit.sample(change, expected), change)

    def test_constructor_headers_separate_direct_calls_annotation_access_and_an_erased_bound(self):
        profile = "admissions"
        self.assertNotIn(profile, profiles.PARTIAL)
        expected = profiles.PROFILES[profile][-1]
        self.assertEqual(expected.split("|"), [
            "admissions", "null:[entry]", "0:[entry, price, gate]", "null:[entry, price, gate, entry]",
            "null:null:[entry, price, gate, entry, floor, audience, entry]",
        ])
        self.assertEqual(reports.observations(profile), {
            "REPORT.calls": 5,
            "REPORT.fallback": [f"{site} {call} (indexed operation may require JVM fallback)"
                                for site, call in [("29:26", "annotations"), ("30:26", "call"),
                                                   ("32:33", "constructors"), ("32:55", "call"), ("33:21", "call")]],
        })
        for change in (expected.replace("entry, price, gate", "entry"), expected.replace("floor, ", ""),
                       expected.replace("price, gate", "gate, price")):
            self.assertEqual(audit.sample(change, expected), change)

    def test_bound_getters_resolve_their_own_signature_in_type_argument_order(self):
        from compiler_profile_grade import witness

        name = "shelf"
        self.assertNotIn(name, profiles.PARTIAL)
        self.assertEqual(profiles.units(name), ["Shelf"])
        expected = profiles.PROFILES[name][-1]
        self.assertEqual(expected, "shelf|0:0:[]|0:[key, value]|0:[key, value, item]|"
                         "0:0:[key, value, item]|0:[key, value, item, spare]")
        for change in (expected.replace("key, value", "value, key"), expected.replace("key, value", "key"),
                       expected.replace("0:0:[]", "0:0:[item]"), expected.replace(", spare", "")):
            response = audit.observations(name, change, {}, False)["values"]["application"]
            self.assertEqual(response, change)
            self.assertEqual(witness(name, dict(status="value_change", witnesses={"application": [expected, response]})),
                             "application")
        contract = reports.observations(name)
        self.assertEqual(contract["REPORT.calls"], 8)
        self.assertEqual([site.partition(" (")[0] for site in contract["REPORT.fallback"]], [
            "28:31 getter", "29:25 parameters", "30:30 getter", "31:28 parameters",
            "32:23 call", "33:41 call", "34:29 getter", "35:25 parameters",
        ])

    def test_callable_flags_and_bound_accessors_have_distinct_positions_and_results(self):
        name = "mixer"
        self.assertIn(name, profiles.PARTIAL)
        self.assertEqual(profiles.units(name), ["Mixer"])
        self.assertEqual(profiles.PROFILES[name][-1], "mixer|true:false|false:true|false:false|3:5:7|7|true:false:9")
        contract = reports.observations(name)
        self.assertEqual(contract["REPORT.calls"], 17)
        self.assertEqual(contract["REPORT.fallback"], [
            f"{site} (indexed operation may require JVM fallback)" for site in [
                "16:57 isConst", "16:77 isLateinit", "19:11 setter", "19:18 call", "20:18 getter", "20:25 call",
                "24:11 setter", "24:18 call", "25:18 getter", "25:25 call", "29:11 setter", "29:18 call",
                "30:18 getter", "30:25 call", "34:15 isOperator", "34:36 isInfix", "34:54 call",
            ]
        ])

    def test_inherited_array_classifiers_include_the_bound_and_each_wrapping_dimension(self):
        from compiler_profile_grade import witness

        name = "array-bounds"
        self.assertNotIn(name, profiles.PARTIAL)
        self.assertEqual(profiles.units(name), ["Archive"])
        expected = profiles.PROFILES[name][-1]
        self.assertEqual(expected, "archive|"
                         "[[Ljava.lang.String;:[[Ljava.lang.String;:[[Ljava.lang.String;:true, "
                         "[Ljava.lang.String;:[[[Ljava.lang.String;:[[[Ljava.lang.String;:true]|"
                         "[[[Ljava.lang.Integer;:[[[Ljava.lang.Integer;:[[[Ljava.lang.Integer;:true, "
                         "[[Ljava.lang.Integer;:[[[[Ljava.lang.Integer;:[[[[Ljava.lang.Integer;:true]")
        for change in (expected.replace("String", "Object"), expected.replace("[[[[L", "[[[L"),
                       expected.replace("true", "false", 1), expected.replace("Ljava.lang.Integer;", "I")):
            response = audit.observations(name, change, {}, False)["values"]["application"]
            self.assertEqual(response, change)
            self.assertEqual(witness(name, dict(status="value_change", witnesses={"application": [expected, response]})),
                             "application")
        contract = reports.observations(name)
        self.assertEqual(contract["REPORT.calls"], 13)
        self.assertEqual([site.partition(" (")[0] for site in contract["REPORT.fallback"]],
                         ["17:23 members", "18:24 typeParameters", "20:28 parameters", "21:25 returnType"])

    def test_java_covariant_members_keep_the_narrow_type_across_both_parent_orders_and_a_relay(self):
        from compiler_profile_grade import witness

        name = "supplier-types"
        self.assertNotIn(name, profiles.PARTIAL)
        self.assertEqual(profiles.dependencies(Path("bundle"), name), [Path("bundle/Suppliers-external")])
        self.assertEqual(profiles.units(name), ["Supply"])
        self.assertIn("integration/compiler_oracles/Suppliers.java", profiles.source_hashes())
        expected = profiles.PROFILES[name][-1]
        narrow = "[batch=ListString, cells=ArrayString, item=String, lookup=String]"
        self.assertEqual(expected.split("|"), ["supply", narrow, narrow, narrow])
        for change in (expected.replace("String", "CharSequence", 4), expected.replace("ArrayString", "ArrayString?"),
                       expected.replace("lookup=String", "lookup=Any"), expected.replace("item=String, ", "")):
            response = audit.observations(name, change, {}, False)["values"]["application"]
            self.assertEqual(response, change)
            self.assertEqual(witness(name, dict(status="value_change", witnesses={"application": [expected, response]})),
                             "application")
        contract = reports.observations(name)
        self.assertEqual(contract["REPORT.calls"], 9)
        self.assertEqual([site.partition(" (")[0] for site in contract["REPORT.fallback"]],
                         ["18:25 members", "19:45 returnType"])

    def test_java_method_bounds_are_compared_independently_of_relayed_array_types(self):
        from compiler_profile_grade import witness

        name = "java-bounds"
        self.assertIn(name, profiles.INDEXED_LIBRARIES)
        self.assertNotIn(name, profiles.PARTIAL)
        self.assertEqual(profiles.dependencies(Path("bundle"), name), profiles.dependencies(Path("bundle"), "java-arrays"))
        self.assertEqual(profiles.JAVA_LIBRARIES[name], profiles.JAVA_LIBRARIES["java-arrays"])
        self.assertEqual(profiles.units(name), ["MethodBounds"])
        expected = "java.bounds|[true:INVARIANT:true:true, true:INVARIANT:true:true]|true|book"
        self.assertEqual(profiles.PROFILES[name][-1], expected)
        for change in (expected.replace("INVARIANT", "IN"), expected.replace("true", "false", 1),
                       expected.replace("true]", "false]"), expected.replace("|true|", "|false|")):
            response = audit.observations(name, change, {}, False)["values"]["application"]
            self.assertEqual(response, change)
            trial = dict(status="value_change", witnesses={"application": [expected, response]})
            self.assertEqual(witness(name, trial), "application")
        contract = reports.observations(name)
        self.assertEqual(contract["REPORT.calls"], 16)
        self.assertEqual([site.partition(" (")[0] for site in contract["REPORT.fallback"]], sorted([
            "9:27 typeParameters", "12:24 parameters", "19:32 members", "22:24 call",
            "23:27 returnType", "23:59 typeParameters",
        ]))

    def test_inherited_accessors_reject_an_unrelated_implementor_without_touching_its_state(self):
        from compiler_profile_grade import witness

        name = "stock-levels"
        self.assertNotIn(name, profiles.PARTIAL)
        contract = reports.observations(name)
        self.assertEqual(contract["REPORT.calls"], 10)
        self.assertEqual([site.partition(" (")[0] for site in contract["REPORT.fallback"]], [
            "23:26 members", "24:25 getter", "25:26 setter", "26:34 parameters", "29:11 callBy",
            "30:24 call", "32:15 call", "38:14 callBy", "38:32 parameters",
        ])
        expected = profiles.PROFILES[name][-1]
        self.assertEqual(expected, "stock|[2:rejected:rejected:3, 2:rejected:rejected:3]|[write2, read2, write2, read2]")
        for outcome, events in (("written:4:4", "write4, read4"), ("written:rejected:4", "write4"),
                                ("rejected:3:3", "read3")):
            output = expected.replace("rejected:rejected:3", outcome).replace("read2", "read2, " + events)
            response = audit.observations(name, output, {}, False)["values"]["application"]
            self.assertEqual(response, output)
            trial = dict(status="value_change", witnesses={"application": [expected, response]})
            self.assertEqual(witness(name, trial), "application")

    def test_inherited_any_checks_redeclarations_overloads_and_the_physical_receiver(self):
        from compiler_profile_grade import witness

        name = "stamp-methods"
        self.assertNotIn(name, profiles.PARTIAL)
        contract = reports.observations(name)
        self.assertEqual(contract["REPORT.calls"], 10)
        self.assertEqual([site.partition(" (")[0] for site in contract["REPORT.fallback"]], [
            "30:40 parameters", "36:27 parameters", "38:16 callBy", "46:25 members",
            "46:57 parameters", "48:17 isAbstract", "48:52 isOpen", "48:83 isFinal",
        ])
        expected = profiles.PROFILES[name][-1]
        restricted = "ok:true/rejected,19/rejected,signed/rejected,2-card/rejected"
        physical = "ok:true/true,19/7,signed/7,2-card/rejected"
        self.assertEqual(expected.partition("|")[2].split(";"),
                         [restricted, restricted, physical, physical, restricted, restricted, restricted])
        for output in (expected.replace("signed/7", "signed/8", 1), expected.replace(restricted, physical, 1),
                       expected.replace("ok:", "unexpected:O/O/O/O:", 1), expected.replace("2-card/rejected", "2-card/7")):
            response = audit.observations(name, output, {}, False)["values"]["application"]
            self.assertEqual(response, output)
            trial = dict(status="value_change", witnesses={"application": [expected, response]})
            self.assertEqual(witness(name, trial), "application")
        self.assertIsNone(witness(name, dict(status="version_disagreement")))
        self.assertIsNone(witness(name, dict(status="application_error")))

    def test_inherited_dispatch_selects_a_receiver_and_preserves_partial_default_order(self):
        from compiler_profile_grade import witness

        name = "dispatch-orders"
        self.assertNotIn(name, profiles.PARTIAL)
        contract = reports.observations(name)
        self.assertEqual(contract["REPORT.calls"], 8)
        self.assertEqual([site.partition(" (")[0] for site in contract["REPORT.fallback"]], [
            "32:22 members", "33:44 parameters", "36:42 call", "37:44 callBy",
            "38:22 callBy", "39:21 callBy", "40:21 callBy",
        ])
        expected = profiles.PROFILES[name][-1]
        sibling = "rejected:rejected:van-2-6:null-2-0:van-2-3:pscspcs"
        parent = "box-1-5:null-2-7:office-2-6:null-2-0:office-2-6:sspscspcs"
        direct = "box-1-5:null-2-7:van-2-6:null-2-0:van-2-3:sspscspcs"
        self.assertEqual(expected, f"dispatch|[{sibling}, {sibling}, {parent}, {direct}]")
        for output in (expected.replace("rejected:rejected", "rejected:null-2-7").replace(":pscspcs", ":spscspcs"),
                       expected.replace("box-1-5", "office-1-5", 1), expected.replace("sspscspcs", "spscspcs", 1),
                       expected.replace("null-2-0", "van-2-3", 1), expected.replace("pscspcs", "pscscps", 1)):
            actual = audit.observations(name, output, {}, False)["values"]["application"]
            self.assertEqual(actual, output)
            trial = dict(status="value_change", witnesses={"application": [expected, actual]})
            self.assertEqual(witness(name, trial), "application")
        self.assertIsNone(witness(name, dict(status="application_error")))

    def test_inherited_suspend_defaults_copy_the_supplied_zero_without_losing_nullability(self):
        from compiler_profile_grade import witness

        name = "bill-totals"
        self.assertNotIn(name, profiles.PARTIAL)
        contract = reports.observations(name)
        self.assertEqual(contract["REPORT.calls"], 8)
        self.assertEqual([site.partition(" (")[0] for site in contract["REPORT.fallback"]], [
            "27:23 members", "28:24 parameters", "32:23 callSuspendBy", "33:25 callSuspendBy",
            "34:25 callSuspendBy", "35:23 callSuspendBy",
        ])
        expected = profiles.PROFILES[name][-1]
        supplied = "5+7:row:8:9/5+5:AC:2:3/5+5:row:3:4"
        events = "bdeacdeabcdeabcde"
        self.assertEqual(expected, f"bills|{supplied}/0+0:row:3:4:{events}|{supplied}/null+null:row:3:4:{events}")
        for before, after in (("0+0", "null+null"), ("null+null", "0+0"), ("5+7", "5+5"), ("acde", "abcde")):
            output = expected.replace(before, after, 1)
            actual = audit.observations(name, output, {}, False)["values"]["application"]
            self.assertEqual(actual, output)
            trial = dict(status="value_change", witnesses={"application": [expected, actual]})
            self.assertEqual(witness(name, trial), "application")
        self.assertIsNone(witness(name, dict(status="application_error")))

    def test_generic_default_method_only_checks_a_class_receiver_on_compatibility_bridges(self):
        from compiler_profile_grade import witness

        name = "depot-routes"
        self.assertNotIn(name, profiles.PARTIAL)
        contract = reports.observations(name)
        self.assertEqual(contract["REPORT.calls"], 7)
        self.assertEqual([site.partition(" (")[0] for site in contract["REPORT.fallback"]],
                         ["29:23 members", "30:28 parameters", "32:24 call", "33:23 callBy"])

        def result(accepted):
            owners = ["warehouse", "warehouse", "counter", *accepted, "vendor"]
            values = [f"true:{owner}-1:{owner}-2" if owner else "rejected" for owner in owners]
            events = [f"{owner}-{arg}" for owner in owners if owner for arg in (1, 2)]
            return f"depot|[{', '.join(values)}]|[{', '.join(events)}]"

        expected = profiles.PROFILES[name][-1]
        self.assertEqual(expected, result((None, None)))
        for owners in ((None, "vendor"), ("vendor", None), ("vendor", "vendor")):
            output = result(owners)
            response = audit.observations(name, output, {}, False)["values"]["application"]
            self.assertEqual(response, output)
            trial = dict(status="value_change", witnesses={"application": [expected, response]})
            self.assertEqual(witness(name, trial), "application")
        self.assertIsNone(witness(name, dict(status="application_error")))

    def test_dynamic_constructor_queries_check_the_modifiers_on_every_abstract_owner(self):
        expected = profiles.PROFILES["abstract"][-1]
        self.assertEqual(expected.split("|"), [
            "class.creation", "[abstract, denied, abstract, required, denied]",
            "[abstract, abstract, abstract, abstract, sealed, abstract fun, final value, "
            "final inner, open, final companion, final data]",
        ])
        report = reports.observations("abstract")
        self.assertEqual(report["REPORT.calls"], 10)
        flags = "isAbstract isSealed isFinal isOpen isFun isValue isInner isCompanion isData".split()
        self.assertEqual([s.split(" (")[0] for s in report["REPORT.fallback"]], [
            "20:38 createInstance", *(f"{line}:14 {name}" for line, name in enumerate(flags, start=33)),
        ])

    def test_both_abstract_parent_orders_require_a_class_receiver_before_dispatch(self):
        from compiler_profile_grade import witness

        name = "courier-calls"
        self.assertNotIn(name, profiles.PARTIAL)
        expected = profiles.PROFILES[name][-1]
        self.assertEqual(expected, "couriers|[true:true:[both7, both8]:[rejected, rejected], "
                                   "true:true:[back7, back8]:[rejected, rejected]]|[both7, both8, back7, back8]|"
                                   "[true:rejected, true:rejected]|candidate:false:true/false|key:false:true/false")
        changes = [
            expected.replace("true:rejected]", "true:true]"),
            expected.replace("candidate:", "other:"),
            expected.replace("key:false", "key:true"),
        ]
        for marker in ("both8", "back8"):
            result = expected.replace(f"{marker}]:[rejected, rejected]", f"{marker}]:[interface9, interface9]")
            calls, events, *comparisons = result.rsplit("|", 4)
            changes.append("|".join((calls, events.replace(marker, marker + ", interface9, interface9"), *comparisons)))
        for output in changes:
            response = audit.observations(name, output, {}, False)["values"]["application"]
            self.assertEqual(response, output)
            trial = dict(status="value_change", witnesses={"application": [expected, response]})
            self.assertEqual(witness(name, trial), "application")
        contract = reports.observations(name)
        self.assertEqual(contract["REPORT.calls"], 21)
        self.assertEqual([site.partition(" (")[0] for site in contract["REPORT.fallback"]],
                         sorted(["31:27 members", "32:32 parameters", "36:31 callBy", "37:24 call",
                                 "66:27 members", "67:36 parameters", "69:26 call", "73:19 callBy",
                                 "96:23 members", "97:32 parameters", "99:22 callBy", "100:23 call"]))

    def test_erased_calls_preserve_the_supplied_boxes_and_the_default_reads_the_setter_value(self):
        from compiler_profile_grade import witness

        name = "erased-gauges"
        self.assertNotIn(name, profiles.PARTIAL)
        expected = profiles.PROFILES[name][-1]
        row = "true:true:byte:3:short:4:byte:5:byte:5"
        counts = "true:count/Integer/0,now/Integer/0,count/Integer/2,now/Integer/2"
        labels = "true:label/String/0,now/String/0,label/String/1,now/String/1"
        suffix = f"|{counts}|{labels}"
        self.assertEqual(expected, f"gauge|[{row}, {row}, {row}]" + suffix)
        outputs = [
            expected.replace("Integer/0", "Object/0"),
            expected.replace("String/0", "CharSequence/0"),
            expected.replace("true:count", "false:count"),
        ]
        for change in (row.replace("byte:3", "int:3"), row.replace("short:4", "int:4"),
                       row.replace("byte:5", "int:5"), row.removesuffix("byte:5") + "short:4"):
            outputs.append(f"gauge|[{change}, {change}, {row}]" + suffix)
        for output in outputs:
            response = audit.observations(name, output, {}, False)["values"]["application"]
            self.assertEqual(response, output)
            trial = dict(status="value_change", witnesses={"application": [expected, response]})
            self.assertEqual(witness(name, trial), "application")
        contract = reports.observations(name)
        self.assertEqual(contract["REPORT.calls"], 22)
        self.assertEqual([site.partition(" (")[0] for site in contract["REPORT.fallback"]], [
            "31:24 members", "34:23 parameters", "35:24 setter", "36:24 parameters",
            "38:24 call", "39:24 callBy", "40:12 callBy", "41:29 call", "42:26 callBy",
            "75:31 members", "76:35 parameters", "78:13 callBy", "78:54 callBy", "80:24 callBy", "81:20 call",
        ])

    def test_text_relays_keep_nonnullable_arguments_through_concrete_java_parents(self):
        from compiler_profile_grade import witness

        name = "text-relays"
        self.assertNotIn(name, profiles.PARTIAL)
        self.assertEqual(profiles.dependencies(Path("bundle"), name), [Path("bundle/KotlinArrays-indexed")])
        self.assertEqual(profiles.JAVA_LIBRARIES[name], profiles.JAVA_LIBRARIES["kotlin-relays"])
        row = "[s/s, s?/s?, l?s?/l?s?, l?s?/l?s?]:null:true"
        expected = profiles.PROFILES[name][-1]
        self.assertEqual(expected, f"relay|[{row}, {row}, {row}]")
        for change in (row.replace("s/s", "s?/s?"), row.replace("l?s?/l?s?", "l?s/l?s"),
                       row.replace("null:true", "null:false")):
            output = f"relay|[{row}, {change}, {change}]"
            response = audit.observations(name, output, {}, False)["values"]["application"]
            self.assertEqual(response, output)
            trial = dict(status="value_change", witnesses={"application": [expected, response]})
            self.assertEqual(witness(name, trial), "application")
        contract = reports.observations(name)
        self.assertEqual(contract["REPORT.calls"], 12)
        self.assertEqual([site.partition(" (")[0] for site in contract["REPORT.fallback"]], [
            "22:35 members", "25:22 parameters", "25:67 returnType",
            "28:35 parameters", "29:27 callBy", "31:49 call",
        ])

    def test_kotlin_relays_keep_declared_nulls_and_erase_raw_method_variables(self):
        from compiler_profile_hybrid import plan_inputs

        name = "kotlin-relays"
        self.assertNotIn(name, profiles.PARTIAL)
        self.assertEqual(profiles.dependencies(Path("bundle"), name), [Path("bundle/KotlinArrays-indexed")])
        self.assertEqual(profiles.JAVA_LIBRARIES[name], profiles.JAVA_LIBRARIES["java-arrays"])
        contract = reports.observations(name)
        self.assertEqual(contract["REPORT.calls"], 14)
        self.assertEqual(len(contract["REPORT.fallback"]), 6)
        _, direct, text, nullable, nested, raw, relay = profiles.PROFILES[name][-1].split("|")
        self.assertEqual(direct, text)
        self.assertEqual(nullable, text.replace("String,", "String?,", 1))
        self.assertIn("List<List<String?>?>?", nested)
        self.assertTrue(raw.endswith("Number=null/42"))
        self.assertEqual(relay, raw.replace("Any?,", "Any,", 1))
        candidates = ["raw-types", "platform-types", name]
        rows = [dict(source=[file + ".kt:1"], paired=candidates, slot=i, method=method, planned=[])
                for i, (file, method) in enumerate((
                    ("InheritedTypes", "erasedKotlinType"), ("InheritedTypes", "reflectedType"),
                    ("TypeAnalyzer", "isFlexibleNullability"),
                ))]
        plan_inputs(rows, candidates, 1)
        self.assertEqual([row["planned"] for row in rows], [[name]] * len(rows))

    def test_raw_types_distinguish_a_raw_parent_from_an_explicit_object_argument(self):
        from compiler_profile_hybrid import plan_inputs

        name = "raw-types"
        self.assertNotIn(name, profiles.PARTIAL)
        self.assertNotIn(name, profiles.INDEXED_LIBRARIES)
        self.assertEqual(profiles.dependencies(Path("bundle"), name), [Path("bundle/RawParent-external")])
        self.assertIn("integration/binary-members/RawParent.java", profiles.source_hashes())
        contract = reports.observations(name)
        self.assertEqual(contract["REPORT.calls"], 14)
        self.assertEqual(len(contract["REPORT.fallback"]), 4)
        _, text, explicit, legacy, relay = profiles.PROFILES[name][-1].split("|")
        self.assertEqual(relay, legacy)
        self.assertIn("List<Array<String>>", text)
        self.assertIn("List<*>;List<String>;List<Array<Any>>;N=42", explicit)
        self.assertIn("List<Any?>;List<Any?>;List<Any?>;Number=42", legacy)
        candidates = ["java-arrays", "platform-types", name]
        rows = [dict(source=[file + ".kt:1"], paired=candidates, slot=i, method=method, planned=[])
                for i, (file, method) in enumerate((
                    ("TypeAnalyzer", "isRawJavaType"), ("TypeAnalyzer", "hasRawJavaParent"),
                    ("InheritedTypes", "rawProjection"), ("InheritedTypes", "rawBound"),
                ))]
        plan_inputs(rows, candidates, 1)
        self.assertEqual([row["planned"] for row in rows], [[name]] * len(rows))

    def test_platform_types_separate_java_slots_from_nullable_kotlin_arguments(self):
        from compiler_profile_hybrid import plan_inputs

        name = "platform-types"
        self.assertNotIn(name, profiles.PARTIAL)
        self.assertEqual(profiles.dependencies(Path("bundle"), name), [Path("bundle/KotlinArrays-indexed")])
        self.assertEqual(profiles.JAVA_LIBRARIES[name], profiles.JAVA_LIBRARIES["java-arrays"])
        contract = reports.observations(name)
        self.assertEqual(contract["REPORT.calls"], 19)
        self.assertEqual(len(contract["REPORT.fallback"]), 9)
        fields = profiles.PROFILES[name][-1].split("|")
        self.assertEqual(fields[1], fields[2])
        self.assertNotIn("?", fields[1])
        self.assertIn(",.?/.?,", fields[3])
        self.assertIn(",.??/.??,", fields[4])
        self.assertEqual(fields[-3:], ["INVARIANT", "null/7,null/7", "8"])
        expected = profiles.PROFILES[name][-1]
        changed = expected.replace("INVARIANT", "OUT")
        self.assertEqual(audit.sample(changed, expected), changed)
        candidates = ["java-arrays", name, "slots"]
        rows = [dict(source=[file + ".kt:1"], paired=candidates, slot=i, method=method, planned=[])
                for i, (file, method) in enumerate((
                    ("InheritedTypes", "javaType"), ("InheritedTypes", "bindings"), ("InheritedTypes", "resolve"),
                    ("InheritedDeclaration", "inheritancePath"), ("ParameterLayout", "slotType"),
                    ("ParameterLayout", "differentErasure"),
                    ("CallableMetadataGenerator", "signatureTokens"),
                ))]
        plan_inputs(rows, candidates, 1)
        self.assertEqual([row["planned"] for row in rows], [[name]] * len(rows))

    def test_numeric_slots_separate_each_invalid_positional_and_named_call(self):
        from compiler_profile_grade import witness

        name = "numeric-slots"
        self.assertEqual(profiles.dependencies(Path("bundle"), name), [Path("bundle/PlatformNumbers-external")])
        self.assertIn("integration/binary-members/PlatformNumbers.java", profiles.source_hashes())
        self.assertNotIn(name, profiles.PARTIAL)
        contract = reports.observations(name)
        self.assertEqual(contract["REPORT.calls"], 5)
        self.assertEqual([v.partition(" (")[0] for v in contract["REPORT.fallback"]],
                         ["19:31 parameters", "20:14 callBy", "21:17 call", "28:32 members"])
        expected = profiles.PROFILES[name][-1]
        self.assertEqual(expected.split("|")[1:], ["rejected"] * 16)
        for value, result in [("7", "application"), ("ClassCastException", None)]:
            trial = dict(status="value_change", witnesses={"application": [expected, expected.replace("rejected", value, 1)]})
            self.assertEqual(witness(name, trial), result)

    def test_projection_views_pin_each_full_transcript_and_the_indexed_parent(self):
        from compiler_profile_grade import witness

        name = "projection-views"
        self.assertEqual(profiles.dependencies(Path("bundle"), name), [Path("bundle/ProjectionParent-indexed")])
        self.assertIn("integration/binary-members/ProjectionParent.kt", profiles.source_hashes())
        self.assertNotIn(name, profiles.PARTIAL)
        contract = reports.observations(name)
        self.assertEqual(contract["REPORT.calls"], 10)
        self.assertEqual(len(contract["REPORT.fallback"]), 4)
        old = "projection.views|+,+,+,+++,-,+,++,,:|=,+,+,+==,=,=,=+,,:|=,+,+,+==,=,=,=+,,:|=+,++,++,++==+,=+,=+,=++,+,:=|=:="
        new = "projection.views|+,+,+,+++,-,+,++,,:|+,+,+,+++,-,+,++,,:|+,+,+,+++,-,+,++,,:|++,++,++,+++++,-+,++,+++,+,:+|+:-"
        expected = profiles.PROFILES[name][-1]
        for version, valid, other in (("2.4.21", old, new), ("2.5.0", new, old)):
            def read(raw):
                return audit.observations(name, raw, {}, False, version=version)["values"]["application"]
            self.assertEqual(read(valid), expected)
            for change in (other, valid[:-1] + "+", expected, valid.replace(",+,", ",=,", 1),
                           valid.replace("++", "++/==", 1), valid.replace("+++", "---", 1)):
                result = read(change)
                self.assertNotEqual(result, expected)
                for actual, wanted, field, label in zip(
                        change.split("|"), valid.split("|"), result.split("|"), expected.split("|"), strict=True):
                    self.assertEqual(field, label if actual == wanted else "unexpected " + actual)
                trial = dict(status="value_change", witnesses={"application": [expected, result]})
                self.assertEqual(witness(name, trial), "application")
        with self.assertRaises(ValueError):
            audit.observations(name, old, {}, False)

    def test_projection_generation_prefers_inputs_with_both_kotlin_and_explicit_java_lists(self):
        from compiler_profile_hybrid import plan_inputs

        candidates = ["generic", "java-arrays", "projection-views"]
        rows = [dict(source=[file + ".kt:1"], paired=candidates, slot=i, method=method, planned=[])
                for i, (file, method) in enumerate((
                    ("TypeAnalyzer", "redundantProjection"), ("GenericTokens", "registeredType"),
                ))]
        plan_inputs(rows, candidates, 1)
        self.assertEqual([row["planned"] for row in rows], [["projection-views"]] * len(rows))

    def test_java_arrays_lead_flexible_signatures_and_back_up_generic_class_tokens(self):
        from compiler_profile_hybrid import plan_inputs

        candidates = ["generic", "java-arrays", "hierarchy"]
        rows = [dict(source=[file + ".kt:1"], paired=candidates, slot=i, method=method, planned=[])
                for i, (file, method) in enumerate((
                    ("GenericTokens", "classToken"), ("TypeAnalyzer", "containsFlexibleArray"),
                    ("TypeAnalyzer", "hasFlexibleArrayElements"), ("CallableMetadataGenerator", "signatureTokens"),
                    ("InheritedTypes", "inheritedSignature"), ("InheritedTypes", "withInheritedVariance"),
                ))]
        plan_inputs(rows, candidates, 1)
        self.assertEqual([row["planned"] for row in rows], [["generic"]] + [["java-arrays"]] * 5)
        rows[0].update(paired=["hierarchy", "java-arrays"], planned=[])
        plan_inputs(rows[:1], candidates, 1)
        self.assertEqual(rows[0]["planned"], ["java-arrays"])

    def test_overload_count_and_both_dispatch_results_are_independent(self):
        expected = profiles.PROFILES["internal-paths"][-1]
        fields = expected.split("|")
        self.assertEqual(fields[1:4], ["2", "[INTERNAL:7, PUBLIC:row]", "[INTERNAL:7, PUBLIC:row]"])
        fields[1] = "1"
        partial = "|".join(fields)
        self.assertEqual(audit.sample(partial, expected), partial)
        for incomplete in ("|".join(fields[1:]), "|".join(fields[:2] + fields[3:]),
                           partial.replace("|1|", "||"), partial + "\n" + expected):
            with self.assertRaises(audit.SampleError):
                audit.sample(incomplete, expected)

    def test_hidden_parent_precedes_unrelated_lookups_when_paired(self):
        from compiler_profile_hybrid import plan_inputs

        profiles = ["related-indexed", "internal-paths"]
        rows = [dict(source=[file + ".kt:1"], paired=profiles, slot=i, method=method, planned=[])
                for i, (file, method) in enumerate((
                    ("IndexScope", "hiddenMember"), ("IndexScope", "inheritedBy"),
                    ("IndexScope", "missingInternals"), ("IndexScope", "overridingDeclarations"),
                    ("CallableAnalyzer", "requiresParent"),
                ))]
        plan_inputs(rows, profiles, 1)
        for row in rows:
            self.assertEqual(row["planned"], ["internal-paths"])

    def test_suspend_masks_check_context_slots_on_both_sides_of_the_word_boundary(self):
        name = "masks"
        self.assertNotIn(name, profiles.PARTIAL)
        self.assertEqual(profiles.dependencies(Path("bundle"), name), [Path("bundle/MaskLibrary-external")])
        expected = "mask.inherited|31|47|55|38/38|33"
        self.assertEqual(profiles.PROFILES[name][-1], expected)
        for result in ("38/0|33", "0/38|33", "38/38|0"):
            observed = expected.replace("38/38|33", result)
            self.assertEqual(audit.observations(name, observed, {}, False)["values"]["application"], observed)

    def test_suspend_results_pin_resumed_and_immediate_returns_without_full_fallback(self):
        name = "suspend-results"
        self.assertNotIn(name, profiles.PARTIAL)
        self.assertNotIn(name, profiles.LITE_PROFILES)
        expected = profiles.PROFILES[name][-1]
        cases = expected.split("|")[1:]
        self.assertEqual([case.split("=", 1)[0] for case in cases],
                         ["now.pos", "now.map", "later.pos", "later.map"])
        self.assertEqual([case.split("=", 1)[1] for case in cases[:2]],
                         [case.split("=", 1)[1] for case in cases[2:]])
        for case in cases:
            self.assertIn("Ticket(text=7), null", case)
            self.assertIn("Payload(data=bridge), Payload(data=bridge)", case)
            self.assertIn("kotlin.Unit, null", case)

    def test_column_defaults_and_explicit_arguments_belong_to_individual_targets(self):
        name = "column-labels"
        self.assertEqual(profiles.LIBRARIES[name], profiles.LIBRARIES["binary-labels"])
        self.assertNotIn(name, profiles.PARTIAL | profiles.INDEXED_LIBRARIES)
        default = "[id/key=java.lang.Integer[], event=java.lang.String[][]]"
        _, owner, ctor, param, prop, getter, setter, value, method, key = profiles.PROFILES[name][-1].split("|")
        self.assertEqual([owner, getter, key], [default] * 3)
        self.assertEqual([ctor, param, prop, setter, value, method], [
            "[start=long]", "[input=java.lang.String]", "[title=java.lang.String[]]",
            "[write=java.lang.Integer[]]", "[output=java.lang.Byte[]]", "[fetch=int]",
        ])
        contract = reports.observations(name)
        self.assertEqual((contract["REPORT.calls"], len(contract["REPORT.fallback"])), (18, 13))

    def test_lite_profiles_load_the_official_adapter_only_in_the_transformed_program(self):
        for name in ("lite", "lite-shadow", "lite-owners", "lite-parents", "facades"):
            oracle, plugin = self.commands(name)
            with self.subTest(name=name):
                def paths(command):
                    return command[command.index("-classpath") + 1].split(os.pathsep)
                self.assertEqual(paths(oracle), ["runtime", "dsl", "lite"])
                self.assertEqual(paths(plugin), [*paths(oracle), "bridge"])
                self.assertIn(name, profiles.ADAPTER_PROFILES)

    def test_lite_parents_preserve_order_and_distinguish_inherited_from_overridden_defaults(self):
        profile = "lite-parents"
        expected = profiles.PROFILES[profile][-1]
        self.assertEqual(expected.split("|"), [
            "parents", "[Named, Tagged]:false", "[Tagged, Named, Any]:false", "[Base, Named]:true",
            "count/true/8/5", "count/false/14/6/required", "count/true/8/5",
        ])
        for before, after in (("[Named, Tagged]", "[Named, Tagged, Any]"),
                              ("[Tagged, Named, Any]", "[Tagged, Named]"),
                              ("[Base, Named]", "[Named, Base]"), (":true", ":false"), (":false", ":true"),
                              ("count/true/8/5", "count/false/8/4"), ("/14/6", "/8/4"), ("/required", "/8")):
            changed = expected.replace(before, after)
            self.assertNotEqual(changed, expected)
            self.assertEqual(audit.sample(changed, expected), changed)
        contract = reports.observations(profile)
        self.assertEqual(contract["REPORT.calls"], 18)
        self.assertEqual([s.split(" (")[0] for s in contract["REPORT.fallback"]], [
            "14:22 supertypes", "14:43 classifier", "14:70 simpleName", "15:27 isData",
            "39:24 members", "39:44 name", "40:34 parameters", "41:24 callBy",
            "42:26 isOptional", "44:27 callBy", "45:27 name", "48:16 callBy",
        ])

    def test_lite_user_getters_are_distinct_from_the_two_library_conversions(self):
        profile = "lite-owners"
        self.assertEqual(profiles.PROFILES[profile][-1], "owners|true|true|2")
        self.assertEqual(reports.observations(profile), {"REPORT.calls": 2, "REPORT.fallback": []})

        def redirected(*sites):
            count = len(sites) + 1
            lines = [f"i: Reflekt compilation report: calls={count} constants=0 direct=0 standard=0 "
                     f"indexed={count} fallback=0 unsupported=0 supportedCoverage=100.0%"]
            for i, position in enumerate(sites, 1):
                lines.append(f"i: LiteOwners.kt:{position} Reflekt decision {i} LITE|kotlinx.reflect.lite.jvm|"
                             "java.lang.Class|GET|kotlin|1||kotlinx.reflect.lite.KClass|false Indexed risk=false")
            lines.extend([
                f"i: LiteOwners.kt:22:23 Reflekt decision {count} LITE|kotlinx.reflect.lite.jvm|"
                "kotlinx.reflect.lite.KDeclarationContainer|GET|companionObject|0||kotlinx.reflect.lite.KClass|"
                "false Indexed risk=true",
                "i: LiteOwners.kt:22:23 Reflekt REPORT: companionObject (indexed operation may require JVM fallback)",
            ])
            return "\n".join(lines)

        log = redirected("20:35", "21:36")
        self.assertEqual(reports.observations(profile, log), {
            "REPORT.calls": 3,
            "REPORT.fallback": ["22:23 companionObject (indexed operation may require JVM fallback)"],
        })
        with self.assertRaisesRegex(ValueError, "Incomplete library call"):
            reports.observations(profile, redirected("20:35"))
        for malformed in (redirected("20:35", "20:35"), log.replace("KDeclarationContainer", "KCallable"),
                          log.replace("GET|companionObject|0", "GET|companionObject|1"),
                          log.replace("22:23 Reflekt REPORT", "23:24 Reflekt REPORT")):
            with self.assertRaises(ValueError):
                reports.observations(profile, malformed)

    def test_property_only_providers_feed_a_frozen_settings_consumer(self):
        name = "settings"
        self.assertEqual(profiles.units(name), ["Preferences"])
        self.assertEqual(profiles.PROFILES[name][1:3], ("SettingsReader", "boundary.SettingsReaderKt"))
        self.assertNotIn(name, profiles.PARTIAL)
        self.assertEqual(profiles.INCLUDES[name], "boundary.title|boundary.priority|boundary.label|boundary.publish")
        for command in self.commands(name):
            self.assertEqual(command[-1], profiles.FIXTURES / "Preferences.kt")
            self.assertNotIn(profiles.FIXTURES / "SettingsReader.kt", command)
        expected = profiles.PROFILES[name][-1]
        self.assertEqual(expected, "settings|[label, priority, publish, title]|1:5|desk|desk/new|desk:5")
        for changed in ("settings|[]|null:1|null|null|null", "settings|[excluded]|null:1|null|null|null",
                        expected.replace("1:5", "1:8"), expected.replace("desk/new", "null")):
            self.assertEqual(audit.sample(changed, expected), changed)

    def test_two_partial_facades_are_compiled_together_for_lite(self):
        for command in self.commands("facades"):
            self.assertEqual(command[-2:], [profiles.FIXTURES / file for file in ("Exports.kt", "Facades.kt")])
        self.assertEqual(passes("facades"), 1)
        expected = profiles.PROFILES["facades"][-1]
        self.assertEqual(expected.split("|"), [
            "lite.facades", "[main, names, revision]", "[moduleRoute, privateRoute, publicRoute]",
            "[main, names, publicRoute]",
        ])
        for exports in ("[]", "[main, names]", "[main, names, privateRoute, publicRoute]"):
            changed = expected.rsplit("|", 1)[0] + "|" + exports
            self.assertEqual(audit.sample(changed, expected), changed)

    def test_portable_controls_compile_the_same_runtime_sources_without_the_jvm_backend(self):
        for name in ("portable", "catalog", "portable-views", "portable-factories", "portable-choice"):
            oracle, plugin = self.commands(name)
            self.assertEqual(oracle[-2:], plugin[-2:])
            self.assertEqual(plugin[-2], profiles.CATALOG)
            self.assertNotIn("-Xplugin=plugin.jar", oracle)
            self.assertIn("plugin:io.heapy.reflekt:portable=true", plugin)
            self.assertIn("plugin:io.heapy.reflekt:jvmIndex=false", plugin)
            self.assertNotIn("plugin:io.heapy.reflekt:jvmIndex=true", plugin)

    def test_portable_retention_has_all_dependencies_and_a_separate_consumer(self):
        name = "portable-tags"
        self.assertEqual(passes(name), 2)
        self.assertNotIn(name, profiles.PARTIAL)
        self.assertEqual(profiles.dependencies(Path("bundle"), name), [])
        self.assertEqual(profiles.module_paths(name, Path("classes")),
                         (Path("classes/lib"), Path("classes/client")))
        self.assertEqual(profiles.units(name), ["PublishedTags", "TagReader"])
        runtime = profiles.ADDITIONAL_SOURCES["portable-binary"]
        for producer, reader in zip(self.commands(name), self.commands(name, "TagReader"), strict=True):
            self.assertNotIn(profiles.CATALOG, producer)
            self.assertNotIn(runtime, producer)
            self.assertNotIn(producer[-1], reader)
            self.assertEqual(reader[-3:], [profiles.CATALOG, runtime, profiles.FIXTURES / "TagReader.kt"])
        expected = profiles.PROFILES[name][-1]
        self.assertEqual(expected.split("|")[1:],
                         ["[Preview, Packed, Enabled]", "[Enabled, Preview]"] +
                         ["[Read, Write]"] * 2 + ["[Read, Inspect]"] * 2)
        changed = expected.replace("[Read, Write]", "[]", 1)
        self.assertEqual(audit.sample(changed, expected), changed)
        with self.assertRaises(audit.SampleError):
            audit.sample(changed.rsplit("|", 1)[0], expected)

    def test_dynamic_catalog_queries_preserve_both_filters_and_execute_each_selector_once(self):
        from compiler_profile_grade import witness

        name = "portable-choice"
        self.assertEqual(profiles.units(name), ["CurrentCatalog"])
        self.assertEqual(passes(name), 1)
        self.assertNotIn(name, profiles.PARTIAL)
        expected = profiles.PROFILES[name][-1]
        self.assertEqual(expected, "choice|[Desk:true:false:true, Parcel:false:true:true]|"
                         "[Parcel:false:true:true, Locker:false:false:true]|2")
        for change in ("choice|[]|[]|2", "choice|[]|[]|0", expected.replace("Desk:true:false:true", "Desk:true:false:false"),
                       expected.replace("Parcel:false:true:true", "Parcel:false:true:false")):
            response = audit.observations(name, change, {}, False)["values"]["application"]
            self.assertEqual(response, change)
            self.assertEqual(witness(name, dict(status="value_change", witnesses={"application": [expected, response]})),
                             "application")

    def test_portable_factory_witness_does_not_depend_on_an_invalid_call(self):
        from compiler_profile_hybrid import plan_inputs

        name = "portable-factories"
        self.assertNotIn(name, profiles.PARTIAL)
        self.assertEqual(passes(name), 1)
        rows = [dict(source=["Portable.kt:116"], paired=["catalog", name], slot=0,
                     method="describe", planned=[])]
        plan_inputs(rows, ["catalog", name], 1)
        self.assertEqual(rows[0]["planned"], [name])
        expected = profiles.PROFILES[name][-1]
        self.assertEqual(expected, "portable.factories|[Starter, Plain, Unique]|0|service-1|service-2|2")
        # A missing factory yields a real eligibility result even when execution has to be skipped.
        empty = "portable.factories|[]|0|null|null|0"
        self.assertEqual(audit.sample(empty, expected), empty)
        for incomplete in ("portable.factories||0|null|null|0", empty[:-1], empty.rsplit("|", 1)[0]):
            with self.assertRaises(audit.SampleError):
                audit.sample(incomplete, expected)

    def test_absence_of_default_evaluation_is_distinct_from_truncated_output(self):
        expected = profiles.PROFILES["omissions"][-1]
        self.assertTrue(expected.endswith("|[MPQPQMQQMPPM]"))
        line = expected.rsplit("|", 1)[0] + "|"
        with self.assertRaises(audit.SampleError):
            audit.sample(line, expected)
        self.assertEqual(audit.sample(line + "[]", expected), line + "[]")

    def test_annotation_array_abi_includes_a_second_read_after_mutating_the_copy(self):
        name = "array-roles"
        expected = profiles.PROFILES[name][-1]
        self.assertEqual(expected.split("|")[6], "[name, age]")
        changed = expected.replace("[name, age]", "[changed, age]")
        self.assertEqual(audit.sample(changed, expected), changed)
        with self.assertRaises(audit.SampleError):
            audit.sample(expected.replace("[name, age]", ""), expected)
        contract = reports.observations(name)
        self.assertEqual(contract["REPORT.calls"], 14)
        self.assertEqual(contract["REPORT.fallback"], [
            f"25:50 declaredMembers ({reports.INDEXED_REASON})",
            f"27:28 visibility ({reports.INDEXED_REASON})",
            *[f"{location} ({reports.UNSUPPORTED_REASON})" for location in (
                "36:39 getDeclaredMethod", "37:35 getDeclaredMethod", "38:25 getReturnType", "39:35 getReturnType",
            )],
            *[f"{location} ({reports.INDEXED_REASON})" for location in (
                "47:54 members", "49:29 visibility", "49:46 isFinal",
            )],
        ])

    def test_enum_inventory_distinguishes_missing_declarations_from_a_missing_observation(self):
        expected = profiles.PROFILES["array-roles"][-1]
        prefix, members, inherited = expected.rsplit("|", 2)
        self.assertEqual(members, "[entries:property:PUBLIC, valueOf:function:PUBLIC, values:function:PUBLIC]")
        self.assertEqual(inherited, "[clone:PROTECTED:true, compareTo:PUBLIC:true, name:PUBLIC:true, "
                                    "ordinal:PUBLIC:true, toString:PUBLIC:false]")
        for change in (expected.replace(members, "[]"), expected.replace(inherited, "[]"),
                       expected.replace("PROTECTED", "INTERNAL"), expected.replace("PUBLIC:false", "PUBLIC:true")):
            self.assertEqual(audit.sample(change, expected), change)
        for missing in (prefix, prefix + "|", prefix + "||" + inherited, prefix + "|" + members + "|"):
            with self.assertRaises(audit.SampleError):
                audit.sample(missing, expected)

    def test_projected_keys_check_outer_and_inner_parameters_with_full_installed(self):
        name = "projected-keys"
        self.assertIn(name, profiles.PARTIAL)
        self.assertEqual(profiles.PROFILES[name][-1].split("|")[1:],
                         ["[true, true, true, true, true, true]"] * 2)

    def test_class_queries_check_indexed_fallback_with_full_present(self):
        name = "class-queries"
        oracle, plugin = self.commands(name)
        flags = "plugin:io.heapy.reflekt:disabledOptimizations=QUERY_SPECIALIZATION|CONSTANT_FOLDING|DIRECT_INVOCATION"
        self.assertIn(name, profiles.PARTIAL)
        self.assertNotIn(flags, oracle)
        self.assertIn(flags, plugin)
        self.assertNotIn(flags, self.commands("bindings")[1])

    def test_exact_lookup_requires_named_selection_without_either_lookup_pass(self):
        name = "exact-lookup"
        oracle, plugin = self.commands(name)
        self.assertIn(name, profiles.PARTIAL)
        self.assertEqual(passes(name), 1)
        self.assertEqual(oracle[-1], plugin[-1])
        for flag in ("indexIncludes=boundary.Table", "disabledOptimizations=MEMBER_LOOKUP_FUSION|QUERY_SPECIALIZATION"):
            option = "plugin:io.heapy.reflekt:" + flag
            self.assertNotIn(option, oracle)
            self.assertIn(option, plugin)
        expected = reports.observations(name)
        self.assertEqual(expected["REPORT.calls"], 16)
        warnings = expected["REPORT.fallback"]
        self.assertEqual([w.split(" (")[0] for w in warnings],
                         ["20:22 members", "25:31 members", "29:37 call", "29:59 call", "29:82 call"])
        self.assertIn("|duplicate|read|[code, equals, hashCode, lookup, lookup, read, toString]", profiles.PROFILES[name][-1])

    def test_packet_edges_checks_direct_and_substituted_parents_outside_the_index(self):
        name = "packet-edges"
        oracle, plugin = self.commands(name)
        self.assertIn(name, profiles.PARTIAL)
        self.assertEqual(passes(name), 1)
        flag = "plugin:io.heapy.reflekt:indexIncludes=boundary.Sentinel"
        self.assertNotIn(flag, oracle)
        self.assertIn(flag, plugin)
        self.assertIn("Transport<List<T?>>", profiles.PROFILES[name][-1])
        self.assertIn("Transport<List<Int?>>", profiles.PROFILES[name][-1])
        expected = reports.observations(name)
        self.assertEqual(expected["REPORT.calls"], 13)
        self.assertEqual(expected["REPORT.fallback"], [
            f"{location} ({reports.INDEXED_REASON})" for location in
            ("35:38 supertypes", "40:38 nestedClasses", "41:37 sealedSubclasses")
        ])

    def test_transitive_java_parents_need_normal_specialization_and_the_full_fallback(self):
        name = "parent-shapes"
        self.assertIn(name, profiles.PARTIAL)
        self.assertNotIn(name, profiles.INCLUDES)
        self.assertNotIn(name, profiles.LITE_PROFILES)
        oracle, plugin = self.commands(name)
        self.assertEqual(oracle[-1], plugin[-1])
        self.assertFalse(any("disabledOptimizations" in str(arg) for arg in plugin))

    def test_suspend_jvm_exports_use_an_independently_compiled_name_consumer(self):
        self.assertEqual(profiles.dependencies(Path("bundle"), "handles"), [Path("bundle/NamedRoutes-external")])
        self.assertTrue(profiles.LIBRARIES["handles"].is_file())
        oracle, plugin = self.commands("handles")
        self.assertEqual(oracle[-1], plugin[-1])
        self.assertNotIn(profiles.LIBRARIES["handles"], plugin)
        self.assertNotIn("handles", profiles.PARTIAL)

    def test_reflection_fixtures_use_the_real_index_and_no_extra_plugin(self):
        for name in (
            "generic", "slots", "handles", "accessors", "abstract", "bridges",
            "array-roles", "enum-layers", "definite", "omissions",
        ):
            oracle, plugin = self.commands(name)
            self.assertEqual(oracle[-1], plugin[-1])
            self.assertTrue(oracle[-1].is_file())
            self.assertNotIn("-Xplugin=plugin.jar", oracle)
            self.assertIn("plugin:io.heapy.reflekt:jvmIndex=true", plugin)
            self.assertIn("plugin:io.heapy.reflekt:rewriteReflection=true", plugin)
            self.assertNotIn(profiles.CATALOG, plugin)
            self.assertNotIn(name, profiles.PARTIAL)

    def test_multifile_keys_use_one_producer_and_a_separate_binary_reader(self):
        profile = "facade-keys"
        self.assertEqual(profiles.units(profile), ["Messages"])
        self.assertEqual(profiles.PROFILES[profile][1], "MessageReader")
        for path in ("Messages", "Delivery", "MessageReader"):
            source = profiles.FIXTURES / f"{path}.kt"
            self.assertIn(source.relative_to(profiles.ROOT).as_posix(), profiles.source_hashes())
        for command in self.commands(profile):
            self.assertEqual([p.name for p in command[-2:]], ["Delivery.kt", "Messages.kt"])
            self.assertNotIn(profiles.FIXTURES / "MessageReader.kt", command)
        self.assertEqual(reports.observations(profile), {"REPORT.calls": 0, "REPORT.fallback": []})
        expected = profiles.PROFILES[profile][-1]
        self.assertEqual(expected.split("|")[1:4], ["3", "3", "[deliver=42, deliver=mail:ready, sendTo=user:ok]"])
        missing = expected.replace("deliver=42", "null=null")
        self.assertEqual(audit.sample(missing, expected), missing)

    def test_source_reference_producer_and_frozen_reader_are_distinct(self):
        profile = "source-keys"
        self.assertEqual(profiles.units(profile), ["Returns"])
        self.assertEqual(profiles.PROFILES[profile][1], "KeyReader")
        for command in self.commands(profile):
            self.assertEqual([p.name for p in command[-2:]], ["Messages.kt", "Returns.kt"])
            self.assertNotIn(profiles.FIXTURES / "KeyReader.kt", command)
        self.assertEqual(reports.observations(profile), {"REPORT.calls": 0, "REPORT.fallback": []})
        expected = profiles.PROFILES[profile][-1]
        self.assertEqual(expected, "binary.references|[true, true, true]|mail|7|next:ok")
        for missing in (expected.replace("true", "false", 1), expected.replace("|7|", "|1|")):
            self.assertEqual(audit.sample(missing, expected), missing)

    def test_inherited_primitive_and_inner_constructor_keys_are_interchangeable(self):
        from compiler_profile_grade import witness

        name = "ticket-keys"
        self.assertNotIn(name, profiles.PARTIAL)
        expected = profiles.PROFILES[name][-1]
        self.assertEqual(expected, "ticket|[]|[42, 42, 2, 42]|2|45|7")
        for missing in ("[current, read, plus]", "[<init>]", "[get, length]", "[toInt]"):
            output = expected.replace("[]", missing)
            actual = audit.observations(name, output, {}, False)["values"]["application"]
            self.assertEqual(actual, output)
            trial = dict(status="value_change", witnesses={"application": [expected, actual]})
            self.assertEqual(witness(name, trial), "application")
        contract = reports.observations(name)
        self.assertEqual(contract["REPORT.calls"], 11)
        self.assertEqual([site.partition(" (")[0] for site in contract["REPORT.fallback"]], [
            "37:25 declaredMembers", "37:49 constructors", "44:90 call", "45:41 call",
            "46:41 call", "47:23 constructors", "47:45 call",
        ])

    def test_catalog_compares_handles_with_keys_compiled_by_an_independent_reader(self):
        profile = "catalog-keys"
        self.assertEqual(profiles.units(profile), ["Directory"])
        self.assertEqual(profiles.PROFILES[profile][1], "DirectoryReader")
        self.assertNotIn(profile, profiles.PARTIAL)
        reader = profiles.FIXTURES / "DirectoryReader.kt"
        self.assertIn(reader.relative_to(profiles.ROOT).as_posix(), profiles.source_hashes())
        for command in self.commands(profile):
            self.assertNotIn(reader, command)
            self.assertEqual(command[-1], profiles.FIXTURES / "Directory.kt")
        self.assertEqual(reports.observations(profile), {"REPORT.calls": 0, "REPORT.fallback": []})
        expected = profiles.PROFILES[profile][-1]
        self.assertEqual(expected, "catalog.keys|7/7/[]|2/2/[]|2/2/[]|1/1/[]|1/1/[]")
        for value in ("7/7/[active]", "6/6/[resolve]", "7/6/[]"):
            changed = expected.replace("7/7/[]", value)
            self.assertEqual(audit.sample(changed, expected), changed)

    def test_menu_registry_compares_complete_partial_and_declared_only_groups(self):
        name = "menu-registry"
        self.assertEqual(profiles.units(name), ["Menus"])
        self.assertNotIn(name, profiles.PARTIAL)
        self.assertEqual(profiles.PROFILES[name][1], "MenuReader")
        self.assertIn(name, profiles.INDEXED_LIBRARIES)
        self.assertEqual(profiles.LIBRARIES[name], profiles.LIBRARIES["internal-paths"])
        self.assertEqual(profiles.JAVA_LIBRARIES[name], profiles.JAVA_LIBRARIES["internal-paths"])
        for unit in ("Menus", "MenuReader"):
            self.assertIn(f"integration/compiler_oracles/{unit}.kt", profiles.source_hashes())
        self.assertEqual(reports.observations(name), {"REPORT.calls": 0, "REPORT.fallback": []})
        expected = profiles.PROFILES[name][-1]
        _, menu, counter, register, caption, title, filters, search, *toolbars, factory, shortcut, group = expected.split("|")
        self.assertEqual(menu.split("/")[0], "[equals, hashCode, label, open, toString]")
        self.assertEqual(counter, "-/-/[id]/-/[id]")
        self.assertEqual(caption, "-/[equals, hashCode, read, toString]/-/[read]/-")
        self.assertEqual(register.split("/")[1:], ["[equals, hashCode, scan, toString]", "[id]", "[]", "[]"])
        self.assertEqual(title.split("/")[1:], ["[equals, hashCode, read, toString]", "[text]", "[]", "[]"])
        self.assertEqual(filters, "-/-/[enabled]/-/[enabled]")
        self.assertEqual(search, "-/-/[enabled]/[count]/[]")
        self.assertEqual(toolbars, [
            "-/-/[visible]/[remove]/[]", "-/-/[visible]/[]/[]",
            "-/[equals, hashCode, toString, visible]/-/[]/[local]",
            "-/[equals, hashCode, toString, visible]/[hidden]/[]/[]",
            "-/[equals, hashCode, key, toString]/[answer]/[key]/[]",
            "-/[equals, hashCode, key, toString]/[]/[]/[]",
        ])
        self.assertEqual([factory, shortcut, group], ["(label)/[(), (label)]", "none/[(key), (key,rank)]", "none/[]"])
        for changed in (expected.replace("[count]", "[]"), expected.replace("[id]", "-"),
                        expected.replace("/[hidden]/", "/-/"), expected.replace("/-/[]/[local]", "/[local]/[]/[local]"),
                        expected.replace("none/", "?/"), expected.replace("[(), (label)]", "?"),
                        expected.replace("-/-/[enabled]", "-/[count]/[enabled]")):
            self.assertNotEqual(changed, expected)
            self.assertEqual(audit.sample(changed, expected), changed)

    def test_collection_views_distinguish_mutability_and_bottom_types_from_their_jvm_peers(self):
        name = "collection-views"
        self.assertNotIn(name, profiles.PARTIAL)
        self.assertEqual(reports.observations(name), {
            "REPORT.calls": 20,
            "REPORT.fallback": [f"{site} {call} ({reports.INDEXED_REASON})" for site, call in (
                ("25:25", "declaredMemberFunctions"), ("26:25", "typeParameters"),
                ("28:14", "parameters"), ("28:92", "returnType"),
            )],
        })
        expected = profiles.PROFILES[name][-1]
        base, lists, bottom = expected.rsplit("|", 2)
        self.assertEqual(base.count("distinct"), 9)
        self.assertTrue(base.endswith("|[true, true]|16"))
        self.assertEqual((lists, bottom), ("[false, true]", "[false, true]"))
        for change in ("[false, false]", "[true, false]", "[true, true]"):
            for result in (f"{base}|{change}|{bottom}", f"{base}|{lists}|{change}"):
                self.assertNotEqual(result, expected)
                self.assertEqual(audit.sample(result, expected), result)

    def test_generic_registry_reads_declarations_through_a_frozen_caller(self):
        name = "generic-registry"
        self.assertEqual(profiles.units(name), ["Decoders"])
        self.assertEqual(profiles.PROFILES[name][1], "DecoderReader")
        self.assertNotIn(name, profiles.PARTIAL)
        reader = profiles.FIXTURES / "DecoderReader.kt"
        self.assertIn(reader.relative_to(profiles.ROOT).as_posix(), profiles.source_hashes())
        for command in self.commands(name):
            self.assertNotIn(reader, command)
            self.assertEqual(command[-1], profiles.FIXTURES / "Decoders.kt")
        self.assertEqual(reports.observations(name), {"REPORT.calls": 0, "REPORT.fallback": []})
        expected = profiles.PROFILES[name][-1]
        self.assertIn("Key:INVARIANT:[Comparable<Key>]", expected)
        self.assertIn("T:INVARIANT:[CharSequence, Comparable<T>]", expected)
        self.assertEqual(expected.count("merge["), 2)
        self.assertIn("pair[A:INVARIANT:[CharSequence], B:INVARIANT:[Comparable<A>]][A?, B]->Pair<B,A?>", expected)
        for changed in ("decoder.registry|[]|[]", expected.replace("[Number]", "[Any?]"),
                        expected.replace("Comparable<A>", "Comparable<Key>"),
                        expected.replace("A?, B]", "A?, Key]"), expected.replace("Pair<B,", "Pair<Key,")):
            self.assertNotEqual(changed, expected)
            self.assertEqual(audit.sample(changed, expected), changed)

    def test_print_registry_keeps_generic_and_suspend_entries_out_of_typed_searches(self):
        from compiler_profile_grade import witness

        name = "print-registry"
        self.assertEqual(profiles.units(name), ["PrintDefinitions"])
        self.assertEqual(profiles.PROFILES[name][1], "PrintReader")
        self.assertNotIn(name, profiles.PARTIAL)
        reader = profiles.FIXTURES / "PrintReader.kt"
        self.assertIn(reader.relative_to(profiles.ROOT).as_posix(), profiles.source_hashes())
        for command in self.commands(name):
            self.assertNotIn(reader, command)
            self.assertEqual(command[-1], profiles.FIXTURES / "PrintDefinitions.kt")
        self.assertEqual(reports.observations(name), {"REPORT.calls": 0, "REPORT.fallback": []})
        expected = profiles.PROFILES[name][-1]
        self.assertEqual(expected.split("|"), [
            "print", "[compose, copies, duplicate, queue, unlisted]", "[compose, copies]",
            "[[ok]]", "[true]", "[Bundle:false:true:[amount:false], Sheet:true:false:[copies:true]]",
        ])
        for change in (expected.replace("[compose, copies]", "[duplicate]"), expected.replace("[[ok]]", "[]"),
                       expected.replace("[true]", "[false]"), expected.replace("copies:true", "copies:false")):
            trial = dict(status="value_change", witnesses={"application": [expected, audit.sample(change, expected)]})
            self.assertEqual(witness(name, trial), "application")

    def test_route_order_compares_exact_signatures_and_positions_in_a_frozen_reader(self):
        name = "route-order"
        self.assertIn(name, profiles.PARTIAL)
        self.assertEqual(profiles.units(name), ["ScreenLayout"])
        self.assertEqual(profiles.PROFILES[name][1], "RouteOrder")
        for unit in ("ScreenLayout", "RouteOrder"):
            self.assertIn(f"integration/compiler_oracles/{unit}.kt", profiles.source_hashes())
        for command in self.commands(name):
            self.assertEqual(command[-1], profiles.FIXTURES / "ScreenLayout.kt")
            self.assertNotIn(profiles.FIXTURES / "RouteOrder.kt", command)
        self.assertEqual(reports.observations(name), {"REPORT.calls": 0, "REPORT.fallback": []})
        expected = profiles.PROFILES[name][-1]
        prefix, base, screen, labels, catalog, parameters = expected.split("|")
        self.assertEqual(prefix, "routing")
        for group, sizes in [(base, [7, 4, 5, 2]), (screen, [17, 11, 10, 7]), (labels, [6, 3, 3, 0])]:
            self.assertEqual(group.split("/"), [f"{size}:true:true" for size in sizes])
        for replacement in ("-", "16:true:true", "17:true:false", "17:false:false"):
            changed = expected.replace("17:true:true", replacement)
            self.assertNotEqual(changed, expected)
            self.assertEqual(audit.sample(changed, expected), changed)

        missing = f"routing|{base}|{screen}|-/-/3:true:true/-|{catalog}|{parameters}"
        self.assertEqual(audit.sample(missing, expected), missing)
        self.assertEqual(catalog.split("/"), [
            "[Article, Help, Home]", "[Article, Help]", "Home", "Section<*>", "[K]",
            "[Any, Destination<List<K?>>]", "[Any, Destination<List<String?>>, Section<String>]",
            "[Any, Destination, Section]", "[article]",
            "[Any, Destination<List<receiver Function2<String,Int,String>>>]",
            "[Any, Destination<List<Function2<String,Int,String>>>]",
            "[function valueOf, function values]", "[property entries]",
        ])
        for group in catalog.split("/")[-2:]:
            for replacement in ("-", "[]"):
                lost = expected.replace(group, replacement)
                self.assertNotEqual(lost, expected)
                self.assertEqual(audit.sample(lost, expected), lost)
        ordinary = expected.replace("receiver Function2", "Function2")
        self.assertNotEqual(ordinary, expected)
        self.assertEqual(audit.sample(ordinary, expected), ordinary)
        self.assertEqual(parameters.split("/"), [
            "caption:caption:true", "rows:row:true", "cells:cell:false", "plain:null:false",
            "extras:null:false", "[plain]", "[extras]",
        ])
        for label in ("caption", "row", "cell"):
            missing = expected.replace(f":{label}:", ":null:")
            self.assertNotEqual(missing, expected)
            self.assertEqual(audit.sample(missing, expected), missing)
        for i in range(len(catalog.split("/"))):
            fields = catalog.split("/")
            fields[i] = "-"
            changed = expected.replace(catalog, "/".join(fields))
            self.assertNotEqual(changed, expected)
            self.assertEqual(audit.sample(changed, expected), changed)

    def test_route_registry_keeps_its_reader_out_of_the_mutated_module(self):
        name = "route-registry"
        self.assertEqual(profiles.units(name), ["RouteDefinitions"])
        self.assertEqual(profiles.PROFILES[name][1], "RouteReader")
        self.assertNotIn(name, profiles.PARTIAL)
        reader = profiles.FIXTURES / "RouteReader.kt"
        self.assertIn(reader.relative_to(profiles.ROOT).as_posix(), profiles.source_hashes())
        for command in self.commands(name):
            self.assertNotIn(reader, command)
            self.assertEqual(command[-1], profiles.FIXTURES / "RouteDefinitions.kt")
        expected = profiles.PROFILES[name][-1]
        fields = expected.split("|")
        self.assertEqual(fields[1].count("render"), 2)
        self.assertEqual(fields[3], "[render, reset, update]")
        self.assertEqual(fields[4], "[display, secret, title]")
        self.assertEqual(fields[6], "[]")
        self.assertEqual(fields[7:], ["[count, label]", "[update]", "[render]", "[label]"])
        missing = "|".join([fields[0], "[]", *fields[2:]])
        self.assertEqual(audit.sample(missing, expected), missing)

    def test_member_contract_preserves_every_named_field_and_only_matches_the_selected_getter(self):
        name = "member-contract"
        expected = profiles.PROFILES[name][-1]
        static = "[<get-entries>[]:EnumEntries<Phase>:{}/final, entries[]:EnumEntries<Phase>:PUBLIC/final]"

        def observe(line, version):
            return audit.observations(name, line, {}, False, version=version)["values"]["application"]

        for version, getter, other in [("2.4.21", "PUBLIC", "INTERNAL"), ("2.5.0", "INTERNAL", "PUBLIC")]:
            raw = expected.replace("matches target", static.format(getter))
            self.assertEqual(observe(raw, version), expected)
            incorrect = expected.replace("matches target", static.format(other))
            self.assertEqual(observe(incorrect, version), incorrect)
            for before, after in (
                ("@record:COLD", "@record:WARM"), ("Parent<T>", "Parent<Any>"),
                ("<init><T:INVARIANT:[CharSequence]>", "<init>"), ("List<T?>=", "List<T?>"),
                ("@update:WARM", "@update:COLD"), ("1:CONTEXT", "1:VALUE"), ("LongArray...", "LongArray"),
                ("Pair<String,R?>", "Pair<String,R>"), ("@parent:WARM", ""), ("[batch, key", "[key"),
                ("values[]:Array<Phase>", "values[]:Array<Any>"), (", entries[]:", ", field[]:"),
            ):
                with self.subTest(version=version, marker=before):
                    self.assertIn(before, raw)
                    changed = observe(raw.replace(before, after), version)
                    self.assertNotEqual(changed, expected)
                    original = expected if before in expected else raw
                    self.assertEqual(changed, original.replace(before, after))
            for malformed in (raw.replace("type=Record", "type="), raw.replace("|primary=", "|constructors="),
                              raw.replace("|members=", "|unknown="), raw.replace("|bases=[Parent<T>]", "|bases="),
                              expected, raw + "\n" + raw):
                with self.subTest(version=version, malformed=malformed[:80]):
                    with self.assertRaises(audit.SampleError):
                        observe(malformed, version)
            with self.assertRaises(ValueError):
                observe(raw, None)
        self.assertNotIn(name, profiles.PARTIAL)
        self.assertIn("integration/compiler_oracles/Contract.kt", profiles.source_hashes())

    def test_chart_labels_check_the_whole_list_and_default_initialization_across_batches(self):
        name = "chart-labels"
        self.assertEqual(profiles.units(name), ["ChartTables", "ChartLabels"])
        self.assertEqual(passes(name), 2)
        source = profiles.GENERATORS["ChartTables"]()
        left = ",".join(map(str, range(540)))
        right = ",".join(map(str, range(540, 1080)))
        self.assertIn(f"@Start([{left}])\n@Axis\n@End([{right}])\nclass Chart", source)
        with tempfile.TemporaryDirectory() as work:
            path = Path(work)
            (path / "ChartTables.kt").write_text(source.replace("539])", "540])"))
            with self.assertRaisesRegex(ValueError, "generated source"):
                evidence.replay(path, name, "control")
        labels = "[end=true, scale=LOG, start=true]"
        expected = profiles.PROFILES[name][-1]
        self.assertEqual(expected.split("|"), ["chart", "[]", labels, "[LINEAR, LOG]", labels, "[LINEAR, LOG]"])
        for value in (labels, "[LINEAR, LOG]"):
            changed = expected.replace(value, "[]")
            self.assertEqual(audit.sample(changed, expected), changed)
        self.assertEqual(reports.observations(name), {
            "REPORT.calls": 2, "REPORT.fallback": ["14:49 annotations (indexed operation may require JVM fallback)"],
        })

    def test_payload_fixture_preserves_positions_on_both_sides_of_the_limit(self):
        generated = profiles.GENERATORS["Payload"]()
        values = ",".join(map(str, range(1025)))
        self.assertEqual(generated.count(f"@Series({values})"), 2)
        left = ",".join(map(str, range(512)))
        right = ",".join(map(str, range(512, 1025)))
        self.assertEqual(generated.count(f"@Halves([{left}], [{right}])"), 2)
        with tempfile.TemporaryDirectory() as work:
            folder = Path(work)
            (folder / "Payload.kt").write_text(generated.replace("1023,1024", "1023,1023"))
            with self.assertRaisesRegex(ValueError, "generated source"):
                evidence.replay(folder, "payload", "control")

    def test_parent_readers_use_an_unmodified_library_and_need_no_full_on_the_plugin_classpath(self):
        for name in ("method-owners", "method-parameters"):
            oracle, plugin = self.commands(name)
            with self.subTest(name=name):
                self.assertIn("full", oracle[oracle.index("-classpath") + 1].split(os.pathsep))
                self.assertEqual(["runtime", "dsl"], plugin[plugin.index("-classpath") + 1].split(os.pathsep))
                self.assertNotIn(name, profiles.PARTIAL)
                self.assertNotIn(name, profiles.INDEXED_LIBRARIES)
                self.assertEqual(profiles.LIBRARIES[name], profiles.FIXTURES / "MethodParents.kt")
                self.assertTrue(any(" members " in warning for warning in reports.observations(name)["REPORT.fallback"]))
                self.assertNotIn(profiles.LIBRARIES[name], plugin)
        self.assertEqual("OwnerReader", profiles.PROFILES["method-owners"][1])

    def test_binary_method_reports_match_complete_getter_signatures_and_totals(self):
        profile = "method-parameters"
        source = "MethodParameters.kt"
        summary = ("i: Reflekt compilation report: calls=3 constants=0 direct=0 standard=0 indexed=3 "
                   "fallback=0 unsupported=0 supportedCoverage=100.0%")
        rows = [summary]
        calls = (("30:19", "KCallable", "parameters", "kotlin.collections.List"),
                 ("36:47", "KClass", "members", "kotlin.collections.Collection"),
                 ("38:64", "KMutableProperty", "setter", "kotlin.reflect.KMutableProperty.Setter"))
        for index, (site, owner, name, result) in enumerate(calls, 1):
            rows.append(f"i: {source}:{site} Reflekt decision {index} KOTLIN|kotlin.reflect.{owner}|"
                        f"kotlin.reflect.{owner}|GET|{name}|0||{result}|false Indexed risk=false")
        observed = "\n".join(rows)
        for bad in (observed.replace("KClass", "KParameter"), observed.replace("|GET|setter", "|FUNCTION|setter"),
                    observed.replace("kotlin.collections.List", "kotlin.Unit"),
                    observed.replace("kotlin.reflect.KMutableProperty.Setter", "kotlin.reflect.KProperty.Getter")):
            with self.subTest(bad=bad), self.assertRaises(ValueError):
                reports.observations(profile, bad)
        # A smaller, internally consistent public report is evidence of missing calls.
        self.assertEqual(reports.observations(profile, observed), {"REPORT.calls": 3, "REPORT.fallback": []})
        for name, calls, risks in (("method-owners", 37, 22), ("method-parameters", 15, 5)):
            valid = reports.observations(name)
            self.assertEqual(valid["REPORT.calls"], calls)
            self.assertEqual(len(valid["REPORT.fallback"]), risks)

    def test_parameter_annotation_regression_needs_a_public_warning_at_the_real_slot(self):
        message = "31:42 annotations (unsupported operation requires JVM reflection)"
        actual = "\n".join((
            "i: Reflekt compilation report: calls=1 constants=0 direct=0 standard=0 indexed=0 "
            "fallback=0 unsupported=1 supportedCoverage=0.0%",
            "i: MethodOwners.kt:31:42 Reflekt decision 1 KOTLIN|kotlin.reflect.KParameter|kotlin.reflect.KParameter|"
            "GET|annotations|0||kotlin.collections.List|false Unsupported risk=true",
            "i: MethodOwners.kt:31:42 Reflekt REPORT: annotations (unsupported operation requires JVM reflection)",
        ))
        self.assertEqual(reports.observations("method-owners", actual)["REPORT.fallback"], [message])
        for bad in (actual.replace("KParameter", "KCallable"), actual.replace("31:42", "30:40"),
                    actual.rsplit("\n", 1)[0], actual.replace("requires JVM reflection", "changed")):
            with self.assertRaises(ValueError):
                reports.observations("method-owners", bad)

    def test_inherited_setter_and_argument_annotations_are_distinct(self):
        value = profiles.PROFILES["method-parameters"][-1]
        self.assertIn("topic=value:1:VALUE:String:[class-value]:true:[class-write]", value)
        self.assertIn("topic=value:1:VALUE:String:[local]:true:[]", value)
        self.assertIn("explicit=number:1:VALUE:Int:[written]:false:[]", value)
        self.assertIn("delegated=null:1:VALUE:Int:[delegate]:false:[]", value)
        self.assertIn("hidden=null:1:VALUE:Int:[]:false:[]", value)
        self.assertIn("field=null:1:VALUE:Int:[]:false:[]", value)
        self.assertIn("custom=input:1:VALUE:Int:[]:false:[real]", value)
        self.assertIn("restricted=value:1:VALUE:Int:[]:false:[visible]", value)

    def test_inherited_dispatch_keeps_the_wrong_release_and_independent_changes_visible(self):
        interface = ("interface-only,-,interface/-,-,interface-value/"
                     "-,interface-property/-,interface-read/-,interface-write/-,interface-value")
        parent = ("interface-only,-,abstract/-,-,abstract-value/"
                  "-,interface-property/-,abstract-read/-,abstract-write/-,abstract-value")
        old = (f"F,F,O,F,O,F,O,F,O/{interface}/" + ";".join(["var:store/read,var:store/read"] * 4)
               + f"/{interface};{interface}")
        new = ("F,F,O,A,A,A,A,A,A/-,-,class/-,class-value,class-value/"
               "-,interface-property/-,class-read/-,class-write/-,class-value/"
               "val:view/read,val:-/-;val:view/read,val:-/-;var:store/read,var:store/read;"
               f"val:projection/read,val:-/-/{parent};{parent}")
        expected = profiles.PROFILES["method-owners"][-1]
        prefix = expected.rsplit("|", 1)[0] + "|"
        for version, valid, other in (("2.4.21", old, new), ("2.5.0", new, old)):
            def read(raw):
                return audit.observations("method-owners", raw, {}, False, version=version)["values"]["application"]
            self.assertEqual(expected, read(prefix + valid))
            self.assertEqual(expected.replace("[]", "[missing]"), read(prefix.replace("[]", "[missing]") + valid))
            for invalid in (other, valid + "-extra", valid.replace("read", "write"), "matches target dispatch",
                            valid.replace("store/read", "view/read", 1), valid.replace("var:", "val:", 1),
                            valid.rpartition(";")[0] + ";" + (parent if version == "2.4.21" else interface),
                            valid.replace("projection/read", "projection/projection") if version == "2.5.0"
                            else valid.replace("interface-value", "abstract-value", 1)):
                self.assertEqual(prefix + "unexpected " + invalid, read(prefix + invalid))
        with self.assertRaises(ValueError):
            audit.observations("method-owners", prefix + old, {}, False)

    def test_unit_getters_keep_their_result_and_overloaded_receiver_annotations(self):
        name = "flag-board"
        self.assertNotIn(name, profiles.PARTIAL)
        self.assertNotIn(name, profiles.INDEXED_LIBRARIES)
        self.assertEqual(profiles.dependencies(Path("fixture"), name), [Path("fixture/TraceFlags-external")])
        self.assertEqual(reports.observations(name), {
            "REPORT.calls": 9,
            "REPORT.fallback": [f"{site} {call} (indexed operation may require JVM fallback)"
                                for site, call in [("13:31", "members"), ("15:25", "getter"), ("16:27", "parameters"),
                                                   ("18:28", "returnType"), ("19:31", "annotations")]],
        })
        expected = profiles.PROFILES[name][-1]
        self.assertEqual(expected, "flags|[false:true:Double[][]:Float[], true:true:Long[][]:Byte[]]")
        for change in (expected.replace("Double[][]", "double"), expected.replace("Byte[]", "byte"),
                       expected.replace(":true:", ":false:")):
            self.assertEqual(audit.sample(change, expected), change)

    def test_binary_array_overloads_match_method_and_parameter_by_boxed_component(self):
        from compiler_profile_grade import witness

        name = "transfers"
        self.assertNotIn(name, profiles.PARTIAL)
        self.assertNotIn(name, profiles.INDEXED_LIBRARIES)
        self.assertEqual(profiles.dependencies(Path("fixture"), name), [Path("fixture/Transfers-external")])
        for command in self.commands(name):
            self.assertNotIn(profiles.LIBRARIES[name], command)
            self.assertEqual(command[-1], profiles.FIXTURES / "TransferQueue.kt")
        self.assertEqual(reports.observations(name), {
            "REPORT.calls": 10,
            "REPORT.fallback": [f"{site} {call} (indexed operation may require JVM fallback)"
                                for site, call in [("12:32", "members"), ("14:28", "parameters"),
                                                  ("21:21", "annotations"), ("21:82", "isAbstract")]],
        })
        expected = profiles.PROFILES[name][-1]
        self.assertEqual(expected, "transfers|[large:Long[]:Byte[][]:true, number:String[]:Integer[][]:true]")
        for change in ("transfers|[large:long:byte:true, number:String:int:true]",
                       "transfers|[large:String[]:Integer[][]:true, number:Long[]:Byte[][]:true]",
                       expected.replace("true", "false", 1), expected.replace("true]", "false]")):
            observed = audit.sample(change, expected)
            self.assertEqual(observed, change)
            self.assertEqual(witness(name, dict(status="value_change", witnesses={"application": [expected, observed]})),
                             "application")

    def test_archived_annotations_use_a_separate_unmodified_interface_jar(self):
        name = "archived-annotations"
        self.assertIn(name, profiles.PROFILES)
        self.assertNotIn(name, profiles.PARTIAL)
        self.assertNotIn(name, profiles.INDEXED_LIBRARIES)
        root = Path("fixture")
        self.assertEqual(profiles.dependencies(root, name), [root / "ArchivedContract-external.jar"])
        for command in self.commands(name):
            self.assertNotIn(profiles.LIBRARIES[name], command)
            self.assertEqual(command[-1], profiles.FIXTURES / "ArchivedRoutes.kt")
        self.assertEqual(profiles.PROFILES[name][-1].split("|"), [
            "archive.routes", "[ids:Integer[][]/Long[], names:String[]/int[][]]",
            "[Double:Short[][][]/long[][]:true, Int:String[][]/Double[]:true, Long:Byte[][][]/Float[][]:true, "
            "String:Boolean[][]/Byte[][]:true, Unit:Character[]/Short[][]:true]",
        ])

    def test_inherited_arguments_use_the_same_binary_dependency_query_and_response_as_ic(self):
        name = "binary-arguments"
        root = profiles.ROOT / "integration/binary-arguments"
        for command in self.commands(name):
            self.assertEqual(command[-2:], [root / "Query.kt", profiles.FIXTURES / "BinaryArguments.kt"])
            self.assertNotIn(root / "Inherited.kt", command)
        self.assertEqual(profiles.LIBRARIES[name], root / "Inherited.kt")
        self.assertEqual(profiles.PROFILES[name][-1].partition("|")[2].split(" / ")[0],
                         (root / "expected.txt").read_text().rstrip("\n"))
        self.assertNotIn(name, profiles.PARTIAL)
        self.assertNotIn(name, profiles.INDEXED_LIBRARIES)
        hashes = profiles.source_hashes()
        self.assertEqual(hashes["integration/binary_arguments.py"], profiles.file_hash(root.parent / "binary_arguments.py"))
        wrapper = profiles.FIXTURES / "BinaryArguments.kt"
        self.assertEqual(hashes["integration/compiler_oracles/BinaryArguments.kt"], profiles.file_hash(wrapper))
        for file in ("Query.kt", "Inherited.kt", "expected.txt"):
            self.assertEqual(hashes["integration/binary-arguments/" + file], profiles.file_hash(root / file))

    def test_extension_annotations_come_from_an_unindexed_binary_on_both_versions(self):
        name = "extension-annotations"
        self.assertNotIn(name, profiles.PARTIAL)
        self.assertNotIn(name, profiles.INDEXED_LIBRARIES)
        self.assertEqual(["ExtensionAnnotations"], profiles.units(name))
        self.assertEqual([Path("libs/AnnotatedExtensions-external")], profiles.dependencies(Path("libs"), name))
        hashes = profiles.source_hashes()
        for source in ("AnnotatedExtensions", "ExtensionAnnotations"):
            path = profiles.FIXTURES / (source + ".kt")
            self.assertEqual(profiles.file_hash(path), hashes[path.relative_to(profiles.ROOT).as_posix()])
        expected = profiles.PROFILES[name][-1]
        for version in ("2.4.21", "2.5.0"):
            def observe(value):
                return audit.observations(name, value + "\n", {}, False, version=version)["values"]["application"]
            self.assertEqual(expected, observe(expected))
            for wrong in ("CONTEXT:owner=", "EXTENSION_RECEIVER:null=-", "text:String[]",
                          "state:Boolean[][]", "value:Float[]"):
                changed = expected.replace(wrong, "owner:int")
                self.assertNotEqual(expected, observe(changed), wrong)

    def test_inherited_dispatch_reports_the_shared_query_and_never_the_launcher(self):
        name = "binary-arguments"
        self.assertEqual(reports.report_source(name), profiles.ROOT / "integration/binary-arguments/Query.kt")
        contract = reports.observations(name)
        self.assertEqual(contract["REPORT.calls"], 120)
        self.assertEqual(len(contract["REPORT.fallback"]), 72)
        self.assertIn(f"18:69 setter ({reports.INDEXED_REASON})", contract["REPORT.fallback"])
        site = "integration/binary-arguments/Query.kt:18:69"
        report = "\n".join([
            "i: Reflekt compilation report: calls=1 constants=0 direct=0 standard=0 "
            "indexed=1 fallback=0 unsupported=0 supportedCoverage=100.0%",
            f"i: {site} Reflekt decision 1 KOTLIN|kotlin.reflect.KMutableProperty|kotlin.reflect.KMutableProperty|"
            "GET|setter|0||kotlin.reflect.KMutableProperty.Setter|false Indexed risk=true",
            f"i: {site} Reflekt REPORT: setter ({reports.INDEXED_REASON})",
        ])
        self.assertEqual(reports.observations(name, report), {
            "REPORT.calls": 1, "REPORT.fallback": [f"18:69 setter ({reports.INDEXED_REASON})"],
        })
        for bad in (report.replace(site, "BinaryArguments.kt:18:69"), report.replace("18:69", "18:70"),
                    report.replace("KMutableProperty.Setter", "KCallable"), report.rsplit("\n", 1)[0]):
            with self.assertRaises(ValueError):
                reports.observations(name, bad)

    def test_inherited_dispatch_matches_only_the_pinned_full_target(self):
        name = "binary-arguments"
        prefix = ("binary.arguments|" + (profiles.ROOT / "integration/binary-arguments/expected.txt").read_text().rstrip("\n")
                  + " / wrong, wrong, wrong, wrong, wrong, wrong, wrong, wrong, wrong, 99, 0, cast, cast, cast"
                  + " / SSSSSS -/- concrete/concrete get/set/arg get/set/arg "
                  + "var:class/read var:class/read var:class/read var:-/- / ")
        targets = {
            "2.4.21": "PPPPPP abstract/abstract -/- -/-/- -/-/- var:class/read var:class/read var:class/read var:-/-",
            "2.5.0": "SSPSSS -/- -/concrete -/set/- -/-/arg val:contract/read val:-/- val:-/read val:contract/-",
        }
        expected = profiles.PROFILES[name][-1]
        for version, last in targets.items():
            raw = prefix + last
            def observe(text):
                return audit.observations(name, text + "\n", {}, False, version=version)["values"]["application"]
            self.assertEqual(observe(raw), expected)
            for wrong in (raw.replace("[[I", "[I"), raw.replace("99, 0", "99, 1"),
                          raw.replace("SSSSSS", "SSSSSP"), prefix + next(v for v in targets.values() if v != last),
                          raw.replace("class/read", "class/-"), prefix + last.replace("read", "-"),
                          expected, prefix + "other", prefix.rstrip(" / ")):
                self.assertNotEqual(observe(wrong), expected)
            self.assertIn("other", observe(prefix + "other"))
        with self.assertRaises((ValueError, audit.SampleError)):
            audit.observations(name, raw, {}, False)

    def test_sheet_preserves_selected_cardinality_identity_and_nested_values(self):
        for name in ("binary-layout", "indexed-layout"):
            expected = profiles.PROFILES[name][-1]
            field = "ids:[true:[Ljava.lang.Object;]:[]"
            prefix, selected = expected.rsplit("|", 1)
            self.assertEqual("[id]:[" + field + "]", selected)
            for columns in ("", field + ", " + field, field.replace("true", "false"),
                            field.replace("ids", "aliases"), field.replace("[]", "[INITIAL]"),
                            field.replace("[Ljava", "[[Ljava")):
                observed = prefix + "|[id]:[" + columns + "]"
                actual = audit.observations(name, observed, {}, False)
                self.assertEqual(observed, actual["values"]["application"])
                self.assertNotEqual(expected, observed)

    def test_annotation_providers_and_plain_jars_cannot_reuse_one_another(self):
        indexed, plain = "indexed-layout", "binary-layout"
        self.assertEqual(profiles.LIBRARIES[indexed], profiles.LIBRARIES[plain])
        self.assertEqual(profiles.PROFILES[indexed], profiles.PROFILES[plain])
        self.assertIn(indexed, profiles.INDEXED_LIBRARIES)
        self.assertNotIn(plain, profiles.INDEXED_LIBRARIES)
        self.assertNotIn(indexed, profiles.PARTIAL)
        self.assertNotEqual(profiles.dependencies(Path("fixture"), indexed),
                            profiles.dependencies(Path("fixture"), plain))

    def test_plain_libraries_stay_separate_across_profiles(self):
        base = Path("fixtures")
        a, = profiles.dependencies(base, "inherited")
        b, = profiles.dependencies(base, "creation")
        c, = profiles.dependencies(base, "binary-arrays")
        self.assertEqual(len({a, b, c}), 3)
        self.assertEqual(profiles.dependencies(base, "defaults"), [])
        self.assertNotIn("creation", profiles.PARTIAL)
        self.assertTrue(profiles.LIBRARIES["creation"].is_file())

    def test_cross_module_defaults_use_two_fresh_sibling_outputs_and_only_the_producer_on_the_reader_path(self):
        name = "published-defaults"
        self.assertEqual(profiles.units(name), ["NestedDefaults", "ForeignReaders"])
        self.assertEqual(passes(name), 2)
        self.assertEqual(reports.report_unit(name), "ForeignReaders")
        self.assertEqual(reports.observations(name), {"REPORT.calls": 5, "REPORT.fallback": []})
        self.assertIn(name, profiles.PARTIAL)
        self.assertEqual(profiles.INCLUDES[name], "boundary.*")
        self.assertEqual(profiles.PROFILES[name][-1], profiles.PROFILES["nested-defaults"][-1])
        with tempfile.TemporaryDirectory() as work:
            base = Path(work)
            self.assertEqual(profiles.dependencies(base, name), [])
            cp = dict(runtime="runtime", dsl="dsl", full="full", compiler="K2")
            for plugin in (None, "plugin.jar"):
                root = base / ("plugin" if plugin else "oracle")
                producer, consumer = root / "classes/lib", root / "classes/client"
                paths = {}
                outputs = {}

                def launch(command, log, timeout):
                    app = log.stem == "application"
                    paths[log.stem] = command[command.index("-cp" if app else "-classpath") + 1].split(os.pathsep)
                    if not app:
                        destination = command[command.index("-d") + 1]
                        outputs[log.stem] = destination
                        destination.mkdir(parents=True)
                        if plugin:
                            self.assertIn("-Xplugin=plugin.jar", command)
                            (destination / f"ReflektIndex_{log.stem}.class").touch()
                    log.write_text(profiles.PROFILES[name][-1] if app else "")
                    return 1 if app and plugin else 0

                result = audit.observe(cp, root, name, plugin, [], launch, base)
                self.assertEqual(result["status"], "application_error" if plugin else "ok")
                self.assertEqual(outputs, {"NestedDefaults": producer, "ForeignReaders": consumer})
                self.assertNotIn(str(producer), paths["NestedDefaults"])
                self.assertEqual(paths["ForeignReaders"], [*paths["NestedDefaults"], str(producer)])
                self.assertEqual(paths["application"][:2], [str(producer), str(consumer)])
                if plugin:
                    for unit, output in outputs.items():
                        service = output / "META-INF/services/io.heapy.reflekt.index.ReflektIndex"
                        self.assertEqual(service.read_text(), f"ReflektIndex_{unit}\n")

    def test_nested_annotation_defaults_are_read_from_an_unindexed_jar(self):
        src = profiles.LIBRARIES["binary-layout"]
        self.assertNotEqual(src, profiles.LIBRARIES["binary-arrays"])
        self.assertTrue(src.is_file())
        self.assertEqual(profiles.dependencies(Path("fixture"), "binary-layout"),
                         [Path("fixture") / (src.stem + "-external")])
        self.assertNotIn("binary-layout", profiles.PARTIAL)

    def test_excluded_child_reads_binary_parent_without_installing_full(self):
        name = "links"
        oracle, plugin = self.commands(name)
        self.assertIn("plugin:io.heapy.reflekt:indexIncludes=boundary.Sentinel", plugin)
        self.assertNotIn("plugin:io.heapy.reflekt:indexIncludes=boundary.Sentinel", oracle)
        self.assertEqual(profiles.LIBRARIES[name], profiles.LIBRARIES["inherited"])
        self.assertNotIn(name, profiles.PARTIAL)

    def test_annotation_label_transport_cannot_merge_escaped_and_raw_values(self):
        expected = profiles.PROFILES["spelling"][-1]
        unquoted = expected.replace(r"line\n", "line\n")
        with self.assertRaises(audit.SampleError):
            audit.sample(unquoted, expected)
        for escaped in ("%000a", "%0025000a", "%007c"):
            record = expected.replace(r"line\n", "line" + escaped)
            self.assertEqual(audit.sample(record, expected), record)
            self.assertNotEqual(record, expected)

    def test_transit_labels_compare_five_independent_spellings_without_fallback(self):
        from compiler_profile_grade import witness

        profile = "transit-labels"
        self.assertNotIn(profile, profiles.PARTIAL)
        self.assertEqual(passes(profile), 1)
        self.assertEqual(reports.observations(profile), {"REPORT.calls": 1, "REPORT.fallback": []})
        expected = profiles.PROFILES[profile][-1]
        self.assertEqual(expected, "transit|[true, true, true, true, true]")
        for index in range(5):
            parts = ["true"] * 5
            parts[index] = "false"
            changed = "transit|[" + ", ".join(parts) + "]"
            result = audit.observations(profile, changed, {}, False)
            self.assertEqual(result["values"]["application"], changed)
            outcome = dict(status="value_change", witnesses={"application": [expected, changed]})
            self.assertEqual(witness(profile, outcome), "application")

    def test_delivery_labels_require_the_named_value_beside_an_explicit_empty_default(self):
        profile = "delivery-labels"
        self.assertNotIn(profile, profiles.PARTIAL)
        self.assertEqual(profiles.PROFILES[profile][-1].split("|")[1:],
                         ["[]", "[OPEN]", "0", "true", "true", "false", "1", "[OPEN]"])
        self.assertEqual(reports.observations(profile), {
            "REPORT.calls": 1,
            "REPORT.fallback": ["13:43 annotations (indexed operation may require JVM fallback)"],
        })

    def test_histogram_map_keys_preserve_signed_zero_nan_and_collisions_after_array_writes(self):
        name = "histogram-keys"
        self.assertNotIn(name, profiles.PARTIAL)
        expected = profiles.PROFILES[name][-1]
        self.assertEqual(expected.split("|"), [
            "histogram", "[3, 5]", "[-0.0, NaN]", "[sample, null, other]",
            "[true, true, false, false]", "[true, true]", "true",
        ])
        self.assertEqual(reports.observations(name), {"REPORT.calls": 1, "REPORT.fallback": []})
        for before, after in (
            ("[3, 5]", "[3, -1]"),
            ("[-0.0, NaN]", "[0.0, NaN]"),
            ("[sample, null, other]", "[other, null, other]"),
            ("|true", "|false"),
        ):
            changed = expected.replace(before, after)
            self.assertNotEqual(changed, expected)
            self.assertEqual(audit.sample(changed, expected), changed)
            with self.assertRaises(audit.SampleError):
                audit.sample(expected.replace(before, ""), expected)

    def test_annotation_keys_compare_ordinary_construction_and_generated_metadata(self):
        profile = "annotation-keys"
        self.assertNotIn(profile, profiles.PARTIAL)
        self.assertEqual(profiles.PROFILES[profile][-1].split("|")[1:], [
            "[first, first, other]", "[true, true, true, true, false]", "[true, true, true]",
            "true", "true", "first", "true",
        ])
        self.assertEqual(reports.observations(profile), {
            "REPORT.calls": 2,
            "REPORT.fallback": ["23:45 annotations (indexed operation may require JVM fallback)"],
        })

    def test_inlined_annotation_values_use_the_literal_unindexed_branch(self):
        oracle, plugin = self.commands("spelling")
        self.assertIn("plugin:io.heapy.reflekt:indexIncludes=boundary.Sentinel", plugin)
        self.assertNotIn("plugin:io.heapy.reflekt:indexIncludes=boundary.Sentinel", oracle)
        self.assertNotIn("spelling", profiles.PARTIAL)

    def test_integral_annotations_use_an_unindexed_target_without_full(self):
        oracle, plugin = self.commands("integral-text")
        self.assertIn("plugin:io.heapy.reflekt:indexIncludes=boundary.Sentinel", plugin)
        self.assertNotIn("plugin:io.heapy.reflekt:indexIncludes=boundary.Sentinel", oracle)
        self.assertNotIn("integral-text", profiles.PARTIAL)
        text = profiles.PROFILES["integral-text"][-1]
        for literal in ("(byte)0x80", "(byte)0x7f", "-9223372036854775808L", "9223372036854775807L"):
            self.assertEqual(text.count(literal), 1)

    def test_creation_fallback_changes_only_the_available_adapter(self):
        self.assertIn("creation-full", profiles.PARTIAL)
        self.assertNotIn("creation", profiles.PARTIAL)
        self.assertEqual(profiles.PROFILES["creation-full"], profiles.PROFILES["creation"])
        self.assertEqual(profiles.LIBRARIES["creation-full"], profiles.LIBRARIES["creation"])
        self.assertEqual(profiles.dependencies(Path("bundle"), "creation-full"),
                         profiles.dependencies(Path("bundle"), "creation"))

    def test_java_factories_distinguish_required_and_optional_private_constructors(self):
        name = "jvm-factories"
        self.assertIn(name, profiles.PARTIAL)
        self.assertEqual(profiles.dependencies(Path("bundle"), name), [Path("bundle/BinaryConstructors-external")])
        self.assertEqual(reports.observations(name), {"REPORT.fallback": []})
        expected = profiles.PROFILES[name][-1]
        self.assertEqual(expected, "jvm.factories|start|finish|true|1|17|23|[visible]|mixed|rejected")
        for changed in (expected.replace("mixed", "rejected"), expected.replace("rejected", "wrong")):
            self.assertEqual(audit.sample(changed, expected), changed)

    def test_constructor_rejections_read_the_same_unindexed_library_with_full(self):
        name = "rejections"
        self.assertIn(name, profiles.PARTIAL)
        self.assertEqual(profiles.dependencies(Path("bundle"), name), [Path("bundle/BinaryConstructors-external")])
        self.assertEqual(profiles.PROFILES[name][-1], "binary.rejections|rejected|rejected|rejected|rejected|[]")

    def test_nested_class_default_changes_the_library_but_keeps_the_same_reader(self):
        profile = "nested-defaults"
        self.assertEqual(profiles.units(profile), profiles.units("foreign-defaults"))
        self.assertIn(profile, profiles.PARTIAL)
        self.assertNotIn(profile, profiles.INDEXED_LIBRARIES)
        self.assertEqual(profiles.LIBRARIES[profile].name, "NestedDefaults.kt")
        self.assertEqual(reports.observations(profile), {
            "REPORT.calls": 5,
            "REPORT.fallback": [f"{site} annotations (indexed operation may require JVM fallback)"
                                for site in ("14:33", "17:30")],
        })

    def test_unindexed_companion_reads_are_ordered_in_the_producer(self):
        name = "pickup"
        self.assertIn(name, profiles.PARTIAL)
        self.assertEqual(profiles.INCLUDES[name], "boundary.Sentinel")
        self.assertEqual(profiles.units(name), ["Pickup", "PickupReader"])
        self.assertEqual(passes(name), 2)
        self.assertEqual(reports.report_unit(name), "PickupReader")
        self.assertEqual(reports.observations(name), {"REPORT.calls": 7, "REPORT.fallback": []})
        expected = profiles.PROFILES[name][-1]
        self.assertEqual(expected.split("|"), [
            "pickup", "Pickup:true:[]", "Desk:[route, pickup]", "true:[route, pickup]",
            "null:[route, pickup, locker]", "true:[route, pickup, locker, extra]",
        ])
        for change in (expected.replace("true:[]", "true:[route]"), expected.replace("Desk:", "null:"),
                       expected.replace("route, pickup", "extra, pickup, route"), expected.replace(", locker", "")):
            self.assertEqual(audit.sample(change, expected), change)

    def test_excluded_overload_queries_preserve_cold_and_repeated_header_reads(self):
        name = "freight"
        self.assertIn(name, profiles.PARTIAL)
        self.assertEqual(profiles.INCLUDES[name], "boundary.Sentinel")
        self.assertEqual(profiles.units(name), ["Freight", "FreightQueries"])
        self.assertEqual(passes(name), 2)
        self.assertEqual(reports.report_unit(name), "FreightQueries")
        self.assertEqual(reports.observations(name), {"REPORT.calls": 10, "REPORT.fallback": []})
        expected = profiles.PROFILES[name][-1]
        self.assertEqual(expected.split("|"), [
            "prices", "Shipping:null:[]", "2:[zone]", "[rate]:[zone, range]", "3:2:[zone, range]",
        ])
        for change in (expected.replace("null:[]", "null:[zone]"), expected.replace("2:[zone]", "2:[]"),
                       expected.replace("[rate]", "[]"), expected.replace("3:2:", "2:1:")):
            self.assertEqual(audit.sample(change, expected), change)

    def test_literal_array_shapes_are_compared_across_source_and_binary_owners(self):
        profile = "message-formats"
        self.assertEqual(profiles.units(profile), ["Formats", "MessageQueries"])
        self.assertIn(profile, profiles.PARTIAL)
        self.assertEqual(profiles.INCLUDES[profile], "boundary.Sentinel")
        self.assertEqual(passes(profile), 2)
        self.assertEqual(reports.observations(profile), {"REPORT.calls": 3, "REPORT.fallback": []})
        expected = profiles.PROFILES[profile][-1]
        self.assertEqual(expected, "message.formats|[(boundary.Packet[], [boundary.Packet[][]])]|"
                                   "[(java.lang.String, [int[], java.lang.String[]])]|true")
        for changed in (expected.replace("Packet[][]", "Packet"), expected.replace("String[]", "String"),
                        expected.replace("true", "false")):
            self.assertEqual(audit.sample(changed, expected), changed)

    def test_gate_settings_load_each_accessor_owner_once_and_skip_companion_property_annotations(self):
        name = "gate-settings"
        self.assertNotIn(name, profiles.PARTIAL)
        self.assertEqual(reports.observations(name), {
            "REPORT.calls": 6,
            "REPORT.fallback": [f"{site} (indexed operation may require JVM fallback)"
                                for site in ("51:27 getter", "51:34 annotations", "89:11 setter",
                                             "89:18 call", "91:23 callBy", "93:23 annotations")],
        })
        expected = profiles.PROFILES[name][-1]
        events = ["limit", "permit", "mode", "check"]
        phases = [f"0:[{', '.join(events[:i])}]" for i in (1, 2, 3, 4, 4)]
        self.assertEqual(expected.split("|"), [
            "gates", f"[{', '.join(phases)}]", "/gate,line,seat,write3/6:read0/2:",
            "//7:/2:", "//8:/2:ticket", "//9:/1:door",
        ])
        for event in events:
            self.assertNotEqual(audit.sample(expected.replace(event, ""), expected), expected)
        for change in (expected.replace("check]]", "check, ticket]]"),
                       expected.replace("gate,line,seat,write3", "write0"),
                       expected.replace("//8:/2:ticket", "/ticket/8:/2:"),
                       expected.replace("//9:/1:door", "/door/9:/1:")):
            self.assertEqual(audit.sample(change, expected), change)

    def test_station_reads_initialize_field_and_static_annotations_on_the_physical_owner(self):
        from compiler_profile_grade import witness

        name = "station-labels"
        self.assertNotIn(name, profiles.PARTIAL)
        self.assertEqual(reports.observations(name), {
            "REPORT.calls": 3,
            "REPORT.fallback": [f"{site} (indexed operation may require JVM fallback)"
                                for site in ("76:26 getter", "76:33 annotations")],
        })
        expected = profiles.PROFILES[name][-1]
        events = []
        readings = []
        for value, enum in [(7, None), (1, "store"), (2, "desk"), (5, "room"), (3, "line"),
                            (4, "gate"), (5, "seat"), (6, "row")]:
            if enum:
                events.append(enum)
            readings.append(f"{value}:0:[{', '.join(sorted(events))}]")
        self.assertEqual(expected, f"station|[{', '.join(readings)}]")
        for change in (expected.replace("7:0:[]", "7:0:[store]"), expected.replace("desk, ", ""),
                       expected.replace("line, ", ""), expected.replace("gate, ", ""),
                       expected.replace("seat, ", ""), expected.replace("row, ", "")):
            response = audit.observations(name, change, {}, False)["values"]["application"]
            self.assertEqual(response, change)
            trial = dict(status="value_change", witnesses={"application": [expected, response]})
            self.assertEqual(witness(name, trial), "application")

    def test_explicit_and_omitted_market_regions_match_with_source_and_binary_defaults(self):
        source, binary = "market-local", "market-refresh"
        self.assertEqual(profiles.PROFILES[source], profiles.PROFILES[binary])
        self.assertEqual(profiles.units(source), ["Shipping"])
        self.assertEqual(profiles.units(binary), ["Shipping", "CurrentPolicy"])
        self.assertEqual(profiles.dependencies(Path("base"), source), [])
        self.assertEqual(profiles.dependencies(Path("base"), binary), [Path("base/InitialPolicy-external")])
        current = profiles.FIXTURES / "CurrentPolicy.kt"
        for command in self.commands(source):
            self.assertIn(current, command)
        for command in self.commands(binary):
            self.assertNotIn(current, command)
        for name in (source, binary):
            self.assertNotIn(name, profiles.PARTIAL)
            self.assertEqual(reports.report_unit(name), "Shipping")
            self.assertEqual(reports.observations(name), {
                "REPORT.calls": 3,
                "REPORT.fallback": [f"{site} annotations (indexed operation may require JVM fallback)"
                                    for site in ("19:31", "21:32", "22:35")],
            })
        expected = profiles.PROFILES[source][-1]
        self.assertEqual(expected, "market|replacement|[]|[EAST, WEST]|[[]]|[[EAST]]|true:[EAST, WEST]")
        for changed in (expected.replace("[EAST, WEST]", "[]", 1), expected.replace("[[]]", "[[EAST]]"),
                        expected.replace("[[EAST]]", "[[]]"), expected.replace("true:", "false:")):
            self.assertEqual(audit.sample(changed, expected), changed)

    def test_replacement_updates_omitted_arrays_and_preserves_explicit_empties(self):
        name = "live-policy"
        self.assertEqual(profiles.units(name), ["PolicyReader", "CurrentPolicy"])
        self.assertEqual(profiles.dependencies(Path("base"), name), [Path("base/InitialPolicy-external")])
        self.assertNotIn(name, profiles.PARTIAL)
        self.assertEqual(passes(name), 2)
        self.assertEqual(reports.observations(name), {"REPORT.calls": 3, "REPORT.fallback": []})
        expected = profiles.PROFILES[name][-1]
        self.assertEqual(expected, "live.policy|replacement|[]|[DONE, EAST, START, WEST]|[(0, [0])]|"
                                   "[([START], [[EAST]]), ([], [[EAST]])]")
        for changed in (expected.replace("replacement", "original"), expected.replace("EAST, ", ""),
                        expected.replace("(0, [0])", "(1, [1])"),
                        expected.replace("([START], [[EAST]])", "([], [])"),
                        expected.replace("([], [[EAST]])", "([START], [[EAST]])"),
                        expected.replace("([], [[EAST]])", "([], [])")):
            self.assertEqual(audit.sample(changed, expected), changed)

    def test_replacement_annotation_values_include_both_arrays_in_each_variant(self):
        name = "route-contract"
        self.assertEqual(profiles.units(name), ["RouteContract", "CurrentPolicy"])
        self.assertEqual(profiles.dependencies(Path("base"), name), [Path("base/InitialPolicy-external")])
        self.assertNotIn(name, profiles.INDEXED_LIBRARIES)
        self.assertEqual(passes(name), 2)
        self.assertEqual(reports.observations(name), {
            "REPORT.calls": 1,
            "REPORT.fallback": ["20:24 annotations (indexed operation may require JVM fallback)"],
        })
        expected = profiles.PROFILES[name][-1]
        self.assertEqual(expected, "route.contract|replacement|[[[true, true, true, true]], "
                                   "[[true, true, true, true]], [[true, true, true, true]]]")
        for result in ("[]", "[[false, true, true, true]]", "[[true, false, true, true]]",
                       "[[false, false, true, false]]", "[[false, false, false, true]]"):
            changed = expected.replace("[[true, true, true, true]]", result, 1)
            self.assertEqual(audit.sample(changed, expected), changed)

    def test_feature_lookup_checks_expanded_markers_and_binary_creation_with_fallback(self):
        name = "feature-flags"
        self.assertIn(name, profiles.PARTIAL)
        self.assertEqual(profiles.dependencies(Path("base"), name), [Path("base/Library-external")])
        self.assertEqual(reports.observations(name), {
            "REPORT.calls": 6,
            "REPORT.fallback": ["24:46 findAnnotations (indexed operation may require JVM fallback)",
                                "28:32 findAnnotation (indexed operation may require JVM fallback)"],
        })
        expected = profiles.PROFILES[name][-1]
        self.assertEqual(expected, "features|[[edit, view], []]|[]:[WEST]:true|remote:required")
        for changed in (expected.replace("edit, ", ""), expected.replace("[WEST]", "[]"),
                        expected.replace("remote", "required")):
            self.assertEqual(audit.sample(changed, expected), changed)

    def test_bound_getters_visit_local_and_replaced_type_arguments_once_in_request_order(self):
        name = "published-types"
        self.assertEqual(profiles.units(name), ["Consignment", "PublishedDirectory"])
        self.assertEqual(profiles.dependencies(Path("base"), name), [Path("base/InitialDirectory-indexed")])
        self.assertEqual(reports.report_unit(name), "Consignment")
        self.assertEqual(passes(name), 2)
        self.assertNotIn(name, profiles.PARTIAL)
        self.assertEqual(reports.observations(name), {
            "REPORT.calls": 3,
            "REPORT.fallback": [f"{site} {call} (indexed operation may require JVM fallback)"
                                for site, call in [("21:27", "getter"), ("22:24", "parameters"), ("24:24", "call")]],
        })
        expected = profiles.PROFILES[name][-1]
        all_reads = "[kind, access, region, lot]"
        self.assertEqual(expected.split("|"), [
            "consignment", "0:0:[]", "0:[kind, access]:{}:[kind, access]",
            f"0:{all_reads}:[]:{all_reads}", f"0:{all_reads}:{{}}:{all_reads}",
        ])
        for change in (expected.replace("0:0:[]", "0:0:[kind]"), expected.replace("kind, access", "access, kind"),
                       expected.replace("region, ", ""), expected.replace(", lot]", ", lot, lot]")):
            self.assertEqual(audit.sample(change, expected), change)

    def test_published_superinterface_and_added_parent_annotations_are_read_by_the_old_client(self):
        name = "release-parents"
        self.assertEqual(profiles.units(name), ["CourierReader", "PublishedDirectory"])
        self.assertEqual(profiles.dependencies(Path("base"), name), [Path("base/InitialDirectory-indexed")])
        self.assertEqual(reports.report_unit(name), "CourierReader")
        self.assertEqual(passes(name), 2)
        self.assertNotIn(name, profiles.PARTIAL)
        self.assertEqual(reports.observations(name), {
            "REPORT.calls": 11,
            "REPORT.fallback": [f"{site} {call} (indexed operation may require JVM fallback)"
                                for site, call in [("12:10", "allSuperclasses"), ("22:32", "members"),
                                                  ("22:69", "call"), ("23:32", "isFinal"),
                                                  ("26:15", "isData"), ("26:28", "isFinal"),
                                                  ("26:42", "isAbstract")]],
        })
        expected = profiles.PROFILES[name][-1]
        self.assertEqual(expected.split("|"), [
            "directory", "Courier:[]", "true:[region]", "[Any, Channel, Source, Transport]:[region, access, origin]",
            "ready:true:[region, access, origin, kind]",
            "[false:true:false, false:false:true, true:true:false, false:true:false]",
        ])
        for change in (expected.replace("true:[region]", "true:[]"), expected.replace("Source, ", ""),
                       expected.replace("access, origin]", "origin, access]"), expected.replace(", kind", ""),
                       expected.replace("false:false:true", "true:false:true"),
                       expected.replace("true:true:false", "false:true:false"),
                       expected.replace("false:true:false]", "false:false:true]")):
            self.assertEqual(audit.sample(change, expected), change)

    def test_replacement_markers_defer_new_enum_defaults_until_the_correct_accessor_read(self):
        name = "release-marks"
        self.assertEqual(profiles.units(name), ["MarkReader", "ReleaseMarks"])
        self.assertEqual(profiles.dependencies(Path("base"), name), [Path("base/InitialMarks-indexed")])
        self.assertEqual(reports.report_unit(name), "MarkReader")
        self.assertEqual(passes(name), 2)
        self.assertNotIn(name, profiles.PARTIAL)
        report = reports.observations(name)
        self.assertEqual(report["REPORT.calls"], 14)
        self.assertEqual(len(report["REPORT.fallback"]), 8)
        expected = profiles.PROFILES[name][-1]
        self.assertEqual(expected, "release|alpha:[]|[key]:[read]|[body]:[read, write]|QUERY:[EDIT]")
        for change in (expected.replace("alpha:[]", "alpha:[write]"), expected.replace("[read]", "[]"),
                       expected.replace("read, write", "write, read"), expected.replace("QUERY:[EDIT]", "initial")):
            self.assertEqual(audit.sample(change, expected), change)

    def test_releases_compile_independently_and_run_without_the_old_library(self):
        for name in sorted(profiles.REPLACEMENTS):
            with self.subTest(name=name), tempfile.TemporaryDirectory() as work:
                self.check_release_paths(name, Path(work))

    def check_release_paths(self, name, base):
        caller, library = profiles.units(name)
        old, = profiles.dependencies(base, name)
        paths = {}
        destinations = {}

        def launch(command, log, timeout):
            app = log.stem == "application"
            index = command.index("-cp" if app else "-classpath")
            paths[log.stem] = command[index + 1].split(os.pathsep)
            if not app:
                destinations[log.stem] = Path(command[command.index("-d") + 1])
            log.write_text(profiles.PROFILES[name][-1] if app else "")
            return 0

        cp = dict(runtime="runtime", dsl="dsl", full="full", compiler="K2")
        result = audit.observe(cp, base / "run", name, None, [old], launch, base)
        self.assertEqual(result["status"], "ok")
        root = base / "run/classes"
        self.assertEqual(destinations, {caller: root / "caller", library: root / "replacement"})
        for phase in (caller, library, "application"):
            self.assertEqual(paths[phase].count(str(old)), int(phase == caller))
            for output in destinations.values():
                self.assertEqual(paths[phase].count(str(output)), int(phase == "application"))

    def test_schema_update_compiles_against_the_old_provider_and_runs_with_only_the_new_one(self):
        name = "schema-update"
        self.assertEqual(profiles.units(name), ["HeaderReader", "UpdatedHeader"])
        self.assertEqual(reports.report_unit(name), "HeaderReader")
        self.assertEqual(passes(name), 2)
        self.assertNotIn(name, profiles.PARTIAL)
        self.assertEqual(reports.observations(name), {"REPORT.calls": 3, "REPORT.fallback": []})
        expected = profiles.PROFILES[name][-1]
        self.assertEqual(expected, "headers.schema|queue:3:true|jobs:3:true|batch:9:true")
        for changed in (expected.replace("true", "false"), expected.replace("jobs", "web"), expected.replace("9", "3")):
            self.assertEqual(audit.sample(changed, expected), changed)

        self.assertEqual(profiles.dependencies(Path("lib"), name), [Path("lib/InitialHeader-indexed")])

    def test_multiple_enum_defaults_keep_this_jvms_order_with_explicit_overrides(self):
        from compiler_profile_grade import witness

        name = "offer-page"
        self.assertEqual(profiles.dependencies(Path("lib"), name), [Path("lib/JvmOrder-external")])
        self.assertNotIn(name, profiles.PARTIAL)
        self.assertEqual(passes(name), 1)
        self.assertEqual(reports.observations(name), {
            "REPORT.calls": 2,
            "REPORT.fallback": [f"{site} annotations (indexed operation may require JVM fallback)"
                                for site in ("27:22", "29:32")],
        })
        expected = profiles.PROFILES[name][-1]
        self.assertEqual(expected, "offer|[]|true|SMALL:LOW:PAPER:0|true|true")
        for change in (expected.replace("[]", "[price]"), expected.replace("true|SMALL", "false|SMALL"),
                       expected.replace("PAPER:0", "PAPER:1"), expected.removesuffix("true") + "false"):
            trial = dict(status="value_change", witnesses={"application": [expected, audit.sample(change, expected)]})
            self.assertEqual(witness(name, trial), "application")

    def test_overridden_nested_enum_defaults_initialize_at_each_annotation_read(self):
        from compiler_profile_grade import witness

        name = "enum-layers"
        self.assertEqual(reports.observations(name), {
            "REPORT.calls": 2,
            "REPORT.fallback": ["52:32 annotations (indexed operation may require JVM fallback)"],
        })
        expected = profiles.PROFILES[name][-1]
        self.assertEqual(expected.split("|"), [
            "enum.layers", "[]", "[DONE, DRAFT, EAST, WEST]", "0", "default:0",
            "[DONE, DRAFT, EAST, NORMAL, RUSH, WEST]", "0",
        ])
        for change in (expected.replace("NORMAL, RUSH, ", ""),
                       expected.replace("EAST, WEST", "EAST, NORMAL, RUSH, WEST"),
                       expected.removesuffix("|0") + "|1"):
            trial = dict(status="value_change", witnesses={"application": [expected, audit.sample(change, expected)]})
            self.assertEqual(witness(name, trial), "application")

    def test_nested_defaults_initialize_before_the_first_explicit_annotation_argument(self):
        name = "parcel-order"
        self.assertNotIn(name, profiles.PARTIAL)
        self.assertEqual(passes(name), 1)
        self.assertEqual(reports.observations(name), {
            "REPORT.calls": 2,
            "REPORT.fallback": [f"{site} annotations (indexed operation may require JVM fallback)"
                                for site in ("26:22", "28:29")],
        })
        expected = profiles.PROFILES[name][-1]
        self.assertEqual(expected.split("|"), ["parcel", "[]", "[default, explicit]", "EXPRESS:[BOX]",
                                               "true", "[default, explicit]"])
        for change in (expected.replace("default, explicit", "explicit, default"),
                       expected.replace("|[]|", "|[default]|"), expected.replace("[BOX]", "[]"),
                       expected.replace("true", "false")):
            self.assertEqual(audit.sample(change, expected), change)

    def test_replacement_initializes_new_defaults_before_old_explicit_arguments(self):
        name = "invoice-defaults"
        self.assertEqual(profiles.dependencies(Path("lib"), name), [Path("lib/InitialInvoice-indexed")])
        self.assertEqual(profiles.units(name), ["Invoice", "CurrentInvoice"])
        self.assertEqual(reports.report_unit(name), "Invoice")
        self.assertEqual(passes(name), 2)
        self.assertNotIn(name, profiles.PARTIAL)
        self.assertEqual(reports.observations(name), {
            "REPORT.calls": 9,
            "REPORT.fallback": [f"{site} ({reports.INDEXED_REASON})" for site in (
                "18:22 annotations", "20:31 annotations", "22:31 annotations", "36:33 members", "37:48 parameters",
                "38:24 call", "39:26 callBy", "40:25 callBy",
            )],
        })
        expected = profiles.PROFILES[name][-1]
        self.assertEqual(expected.split("|")[:-2], ["invoice", "[]", "[zone, service]", "[zone, service, label]",
                                                   "FAST:EAST:2:[]", "true:[zone, service, label]"])
        for change in (expected.replace("zone, service", "service, zone"),
                       expected.replace(", label", ""), expected.replace("2:[]", "1:[]"),
                       expected.replace("2:[]", "2:[GIFT]")):
            self.assertEqual(audit.sample(change, expected), change)

    def test_new_parent_method_uses_the_frozen_child_value_type_even_for_defaults(self):
        name = "invoice-defaults"
        expected = profiles.PROFILES[name][-1]
        prefix, packed, draft = expected.rsplit("|", 2)
        self.assertEqual(packed, "3/4 box,5/0 set,0/0 pcs")
        self.assertEqual(draft, "3/4 box,5/null set,null/null pcs")
        for change in (expected.replace(packed, draft), expected.replace(draft, packed),
                       expected.replace("5/0 set", "5/5 set"), expected.replace("0/0 pcs", "0/null pcs")):
            result = audit.observations(name, change, {}, False)
            self.assertEqual(result["values"]["application"], change)
        for missing in (prefix, prefix + "|" + packed, prefix + "||" + draft):
            with self.assertRaises(audit.SampleError):
                audit.sample(missing, expected)

    def test_upgraded_nested_defaults_keep_explicit_arguments_and_use_the_new_marker_hash(self):
        from compiler_profile_grade import witness

        name = "hub-upgrade"
        self.assertEqual(profiles.dependencies(Path("lib"), name), [Path("lib/InitialHubs-indexed")])
        self.assertEqual(profiles.units(name), ["Hubs", "CurrentHubs"])
        self.assertEqual(reports.report_unit(name), "Hubs")
        self.assertEqual(passes(name), 2)
        self.assertNotIn(name, profiles.PARTIAL)
        self.assertEqual(reports.observations(name), {"REPORT.calls": 3, "REPORT.fallback": []})
        expected = profiles.PROFILES[name][-1]
        self.assertEqual(expected.split("|"), ["hubs", "true", "new:7:true/new:3:true/[road:7:true]",
                                               "new:7:true/shop:7:true/[new:5:true, new:7:true]",
                                               "new:9:true/batch:2:true/[]"])
        for change in (expected.replace("|true|", "|false|"), expected.replace("shop:7:true", "shop:1:false"),
                       expected.replace("new:5", "old:5"), expected.replace("/[]", "/[road:7:true]")):
            response = audit.observations(name, change, {}, False)["values"]["application"]
            self.assertEqual(response, change)
            self.assertEqual(witness(name, dict(status="value_change", witnesses={"application": [expected, response]})),
                             "application")

    def test_private_nested_type_does_not_hide_a_named_factory_in_a_binary_owner(self):
        name = "hidden"
        self.assertEqual(profiles.units(name), ["Owner", "Lookup"])
        self.assertEqual(profiles.INCLUDES[name], "boundary.Sentinel")
        self.assertIn(name, profiles.PARTIAL)
        self.assertEqual(reports.observations(name), {
            "REPORT.calls": 9,
            "REPORT.fallback": ["7:32 declaredMemberFunctions (indexed operation may require JVM fallback)"],
        })
        expected = profiles.PROFILES[name][-1]
        self.assertEqual(expected.split("|"), ["binary.private", "[Entry, hidden, visible]", "visible", "1", "Entry:item"])
        for change in (expected.replace("hidden, ", ""), expected.replace("Entry:item", "visible:item")):
            self.assertEqual(audit.sample(change, expected), change)

    def test_binary_extensions_block_only_the_matching_private_member_group(self):
        name = "private-table"
        self.assertEqual(reports.report_source(name), profiles.FIXTURES / "PrivateQueries.kt")
        contract = reports.observations(name)
        self.assertEqual(contract["REPORT.calls"], 31)
        self.assertEqual(contract["REPORT.fallback"], sorted(f"{site} ({reports.INDEXED_REASON})" for site in (
            "6:37 constructors", "6:59 visibility", "7:32 primaryConstructor", "7:52 visibility",
            "8:31 nestedClasses", "9:34 companionObject", "10:35 declaredMemberProperties",
            "11:31 declaredMemberExtensionProperties", "12:32 declaredMemberExtensionFunctions",
            "13:31 members", "16:22 createInstance", "23:29 declaredMemberExtensionProperties",
            "26:29 declaredMemberExtensionFunctions", "30:23 members",
        )))
        expected = profiles.PROFILES[name][-1]
        groups, lookup = expected.rsplit("|", 2)[1:]
        self.assertEqual(groups, "[[title], [caption], [], [route], [route], []]")
        self.assertEqual(lookup, "ambiguous")
        selected = expected.rsplit("|", 1)[0] + "|route"
        self.assertEqual(audit.sample(selected, expected), selected)
        for lost in ("[caption]", "[route]"):
            observed = expected.replace(lost, "[]", 1)
            self.assertNotEqual(observed, expected)
            self.assertEqual(audit.sample(observed, expected), observed)

    def test_binary_creator_ambiguity_is_checked_after_loading_indexed_declarations(self):
        profile = "creator-rows"
        self.assertEqual(profiles.units(profile), ["CreatorRows", "CreatorQueries"])
        self.assertIn(profile, profiles.PARTIAL)
        self.assertNotIn(profile, profiles.INCLUDES)
        self.assertEqual(reports.observations(profile), {
            "REPORT.calls": 21,
            "REPORT.fallback": [f"{site} (indexed operation may require JVM fallback)" for site in (
                "16:25 constructors", "17:23 constructors", "18:22 constructors", "21:45 visibility",
                "22:23 primaryConstructor", "22:43 visibility", "24:34 nestedClasses",
                "27:23 companionObject", "31:26 createInstance",
            )],
        })

    def test_multi_phase_inputs_count_every_compiler_launch(self):
        self.assertEqual(profiles.units("private-table"), ["PrivateOwner", "PrivateQueries"])
        self.assertEqual(profiles.units("parent-rows"), ["RowOrigins", "RowChildren", "RowQueries"])
        self.assertIn("parent-rows", profiles.PARTIAL)
        self.assertEqual(profiles.units("local-rows"), ["LocalRows"])
        self.assertIn("local-rows", profiles.PARTIAL)
        self.assertEqual(set(profiles.INCLUDES["parent-rows"].split("|")), {
            "boundary." + name for name in ("Methods", "Properties", "Included", "Complete", "MethodRelay",
                                             "PropertyRelay", "MethodLeaf", "PropertyLeaf")
        })
        self.assertEqual(profiles.units("binary-slots"), ["BinarySlots", "SlotQueries"])
        self.assertIn("binary-slots", profiles.PARTIAL)
        self.assertEqual(profiles.units("stored"), ["StoredOwner", "StoredQueries"])
        self.assertIn("stored", profiles.PARTIAL)
        self.assertNotIn("stored", profiles.INCLUDES)
        self.assertEqual(profiles.INCLUDES["private-table"], "boundary.Sentinel")
        self.assertFalse(any("indexIncludes" in str(arg) for arg in self.commands("stored")[1]))
        for name in profiles.PROFILES:
            self.assertEqual(passes(name), len(profiles.units(name)) +
                             (name in {"js", "java-history", "retention-history", "header-history"}), name)

    def test_migration_exercises_the_production_full_fallback(self):
        name = "migration"
        self.assertIn(name, profiles.PARTIAL)
        self.assertNotIn(name, profiles.LITE_PROFILES)
        oracle, plugin = self.commands(name)
        self.assertIn("plugin:io.heapy.reflekt:rewriteReflection=true", plugin)
        self.assertIn("plugin:io.heapy.reflekt:mode=REPORT", plugin)
        self.assertEqual(oracle[-1], plugin[-1])

    def test_member_origins_keep_a_neighboring_source_and_an_unindexed_library(self):
        profile = "origin-queries"
        oracle, plugin = self.commands(profile)
        self.assertEqual(oracle[-2:], plugin[-2:])
        self.assertEqual([p.name for p in plugin[-2:]], ["Model.kt", "OriginQueries.kt"])
        self.assertEqual(profiles.LIBRARIES[profile], profiles.LIBRARIES["inherited"])
        self.assertNotIn(profile, profiles.INDEXED_LIBRARIES)
        self.assertIn(profile, profiles.PARTIAL)
        self.assertEqual(reports.observations(profile), {
            "REPORT.calls": 7,
            "REPORT.fallback": [f"{site} memberProperties (indexed operation may require JVM fallback)"
                                for site in ("19:56", "21:49")],
        })

    def test_static_default_and_its_initializer_stay_outside_the_callers_file(self):
        profile = "publish-order"
        oracle, plugin = self.commands(profile)
        self.assertEqual(oracle[-2:], plugin[-2:])
        self.assertEqual([p.name for p in plugin[-2:]], ["Publication.kt", "PublishOrder.kt"])
        self.assertNotIn(profile, profiles.PARTIAL)
        expected = profiles.PROFILES[profile][-1]
        self.assertIn("[file, default, send-default, send-user, class, key, done, key-label, body,", expected)
        for events in ("default, file", "file, withdraw, default"):
            changed = expected.replace("file, default", events)
            self.assertEqual(audit.sample(changed, expected), changed)
        self.assertEqual(reports.observations(profile), {
            "REPORT.calls": 6,
            "REPORT.fallback": [f"{site} (indexed operation may require JVM fallback)" for site in (
                "22:26 callBy", "23:25 callBy", "23:43 parameters", "24:23 callBy", "25:24 callBy", "25:43 parameters",
            )],
        })

    def test_factory_overloads_keep_the_fallback_and_exact_public_ambiguity_sites(self):
        profile = "factory-keys"
        self.assertIn(profile, profiles.PARTIAL)
        self.assertIn("plugin:io.heapy.reflekt:indexIncludes=boundary.Sentinel", self.commands(profile)[1])
        self.assertEqual(profiles.LIBRARIES[profile], profiles.LIBRARIES["creation"])
        self.assertNotIn(profile, profiles.INDEXED_LIBRARIES)
        self.assertEqual(reports.observations(profile), {
            "REPORT.calls": 6,
            "REPORT.fallback": [
                "22:74 constructor (indexed operation may require JVM fallback)",
                "25:16 getParameterTypes (unsupported operation requires JVM reflection)",
                "29:17 constructor (indexed operation may require JVM fallback)",
            ],
        })

    def test_value_class_unboxing_preserves_explicit_nulls_and_precedes_class_initialization(self):
        from compiler_profile_grade import witness

        name = "parcel-rates"
        self.assertNotIn(name, profiles.PARTIAL)
        contract = reports.observations(name)
        self.assertEqual(contract["REPORT.calls"], 13)
        self.assertEqual([site.partition(" (")[0] for site in contract["REPORT.fallback"]], [
            "35:40 parameters", "37:37 call", "39:24 call", "40:25 callBy", "41:27 callBy",
            "43:32 parameters", "45:25 call", "46:24 callBy", "47:32 call", "67:23 constructors",
        ])
        expected = profiles.PROFILES[name][-1]
        self.assertEqual(expected, "parcel|[]|rejected:[]|0/null/null|8/null/3|0/a/1|"
                                   "Price(amount=0)|Price(amount=9)|rejected|LBpcpBcpBepe|"
                                   "[]rejected:[L]:[L4]|[]rejected:[L]:[Lzone]")
        for output in (expected.replace("Price(amount=0)", "null"), expected.replace("rejected:[]", "rejected:[L]"),
                       expected.replace("[L]:[L4]", "[]:[L4]"), expected.replace("[L]:[Lzone]", "[]:[Lzone]"),
                       expected.replace("|rejected|", "|accepted|") + "e", expected.replace("0/a/1", "0/a/null")):
            response = audit.observations(name, output, {}, False)["values"]["application"]
            self.assertEqual(response, output)
            trial = dict(status="value_change", witnesses={"application": [expected, response]})
            self.assertEqual(witness(name, trial), "application")
        self.assertIsNone(witness(name, dict(status="application_error")))

    def test_typed_constructor_publishes_initialization_separately_from_successful_calls(self):
        from compiler_profile_grade import witness

        profile = "ticket-sales"
        self.assertNotIn(profile, profiles.PARTIAL)
        self.assertEqual(reports.observations(profile), {
            "REPORT.calls": 4,
            "REPORT.fallback": [
                "43:25 call (indexed operation may require JVM fallback)",
                "86:23 constructors (indexed operation may require JVM fallback)",
            ],
        })
        expected = profiles.PROFILES[profile][-1]
        prefix, entries = expected.rsplit("|", 1)
        self.assertEqual(prefix, "ticket.sales|[]|[open]|7|8|[open, E3, move4, move5]")
        opened = "[]:[open]:[open, built]"
        cold = "[]:[]:[open, built]"
        self.assertEqual(entries, f"[{cold}, {opened}, {cold}, {cold}, {cold}, {opened}]")
        for changed in (expected.replace("[open]", "[]", 1), expected.replace(cold, opened, 1),
                        expected.replace(opened, cold, 1), expected.replace("[open, built]", "[open]")):
            response = audit.sample(changed, expected)
            self.assertEqual(response, changed)
            trial = dict(status="value_change", witnesses={"application": [expected, response]})
            self.assertEqual(witness(profile, trial), "application")
        self.assertIsNone(witness(profile, dict(status="application_error")))

    def test_job_binding_observes_arity_checks_even_when_both_calls_return_the_right_value(self):
        profile = "job-binding"
        self.assertNotIn(profile, profiles.PARTIAL)
        self.assertEqual(reports.observations(profile), {
            "REPORT.calls": 2,
            "REPORT.fallback": ["38:30 call (indexed operation may require JVM fallback)"],
        })
        expected = profiles.PROFILES[profile][-1]
        self.assertEqual(expected, "jobs.routing|11|11|[enqueue, work, enqueue, work]")
        changed = expected.replace("enqueue", "arity, enqueue")
        self.assertEqual(audit.sample(changed, expected), changed)

    def test_static_calls_validate_the_instance_before_default_evaluation_without_full(self):
        profile = "static-receiver"
        self.assertNotIn(profile, profiles.PARTIAL)
        self.assertEqual(reports.observations(profile), {
            "REPORT.calls": 5,
            "REPORT.fallback": [f"{site} (indexed operation may require JVM fallback)" for site in
                                ("16:28 parameters", "17:26 call", "18:28 callBy", "22:36 callBy")],
        })

    def test_job_index_distinguishes_single_members_collections_and_parent_shapes(self):
        from compiler_profile_grade import witness

        name = "job-index"
        self.assertIn(name, profiles.PARTIAL)
        self.assertIn("plugin:io.heapy.reflekt:indexIncludes=boundary.Sentinel", self.commands(name)[1])
        self.assertEqual(reports.observations(name), {"REPORT.calls": 10, "REPORT.fallback": []})
        expected = profiles.PROFILES[name][-1]
        for field, changed in (
            ("create=fun <init>", "create=[fun <init>]"),
            ("all=[fun <init>]", "all=fun <init>"),
            ("commands=[fun run]", "commands=fun run"),
            ("fields=[val code]", "fields=val code"),
            ("parents=[type Any, type Work]", "parents=[[type Any, type Work], [type Any]]"),
            ("owners=[Any, Work]", "owners=[Work]"),
        ):
            with self.subTest(field=field):
                self.assertIn(field, expected)
                output = expected.replace(field, changed)
                response = audit.observations(name, output, {}, False)["values"]["application"]
                self.assertEqual(response, output)
                trial = dict(status="value_change", witnesses={"application": [expected, response]})
                self.assertEqual(witness(name, trial), "application")

    def test_member_groups_distinguish_private_extensions_reified_functions_and_generic_owners(self):
        from compiler_profile_grade import witness

        profile = "shelf-views"
        self.assertIn(profile, profiles.PARTIAL)
        expected = profiles.PROFILES[profile][-1]
        self.assertEqual(expected.split("|")[1].split(";"), [
            "[check, code, equals, hashCode, owner, toString]", "[check]", "[code]", "[owner]",
            "[check, code, equals, hashCode, toString]", "[code]",
            "[count, equals, hashCode, kind, title, toString]", "[count, kind]", "[title]",
            "[count, equals, hashCode, toString]", "[title]", "[equals, hashCode, item, open, toString]",
        ])
        warnings = [f"{site} ({reports.INDEXED_REASON})" for site in (
            "31:27 members", "32:72 declaredMemberExtensionProperties",
            "34:29 members", "34:59 declaredMemberFunctions", "36:65 members",
        )]
        self.assertEqual(reports.observations(profile), {"REPORT.calls": 13, "REPORT.fallback": warnings})
        for omitted in (warnings[:2], warnings[2:4], warnings[4:]):
            actual = [site for site in warnings if site not in omitted]
            trial = dict(status="diagnostic_change", witnesses={"REPORT.fallback": [warnings, actual]})
            self.assertEqual(witness(profile, trial), "REPORT.fallback")
        self.assertIsNone(witness(profile, dict(status="compiler_error")))

    def test_unindexed_members_only_need_full_for_delegates_and_private_setters(self):
        profile = "unindexed-members"
        self.assertIn(profile, profiles.PARTIAL)
        self.assertIn("plugin:io.heapy.reflekt:indexIncludes=boundary.Sentinel", self.commands(profile)[1])
        self.assertEqual(reports.observations(profile), {
            "REPORT.calls": 9,
            "REPORT.fallback": [f"{site} memberProperties (indexed operation may require JVM fallback)"
                                for site in ("38:40", "39:43")],
        })

    def test_detached_children_need_their_parents_only_for_private_metadata(self):
        profile = "detached-rows"
        self.assertIn(profile, profiles.PARTIAL)
        included = profiles.INCLUDES[profile]
        self.assertEqual(included.split("|"), ["boundary." + name for name in
                                              ("Catalog", "Service", "Shutdown", "Form", "Display", "Editor")])
        self.assertIn("plugin:io.heapy.reflekt:indexIncludes=" + included, self.commands(profile)[1])
        self.assertEqual(reports.observations(profile), {
            "REPORT.calls": 8,
            "REPORT.fallback": [f"{site} (indexed operation may require JVM fallback)" for site in (
                "49:40 memberFunctions", "50:43 memberFunctions", "51:36 memberProperties",
                "52:40 memberProperties", "53:39 memberProperties",
            )],
        })

    def test_private_helpers_are_markers_but_public_or_inherited_interfaces_warn(self):
        profile = "marker-edges"
        self.assertIn(profile, profiles.PARTIAL)
        owners = ["Service", "Basic", "Internal", "Combined", "Methods", "Properties", "Layered"]
        included = "|".join(f"boundary.{name}" for name in owners)
        self.assertIn("plugin:io.heapy.reflekt:indexIncludes=" + included, self.commands(profile)[1])
        self.assertEqual(reports.observations(profile), {
            "REPORT.calls": 7,
            "REPORT.fallback": [f"{site} (indexed operation may require JVM fallback)" for site in (
                "40:42 memberFunctions", "41:46 memberProperties", "42:40 memberFunctions",
            )],
        })

    def test_command_factory_observes_dsl_bindings_without_full(self):
        profile = "command-factory"
        self.assertNotIn(profile, profiles.PARTIAL)
        self.assertEqual(reports.observations(profile), {
            "REPORT.calls": 8,
            "REPORT.fallback": [f"{site} createInstance (indexed operation may require JVM fallback)"
                                for site in ("22:68", "28:20")],
        })
        calls, _ = reports.SOURCE_CONTRACTS[profile]
        self.assertEqual({owner for owner, _ in calls.values()}, {reports.DSL})
        self.assertEqual({signature for _, signature in calls.values() if "|createInstance|" in signature}, {
            "FUNCTION|createInstance|1||*", "FUNCTION|createInstance|1|kotlin.collections.Map|*",
            "FUNCTION|createInstance|1|kotlin.Function1|*",
        })

    def test_nonreflection_lookalikes_have_no_expected_warnings(self):
        self.assertIn("owned", profiles.PARTIAL)
        self.assertEqual(reports.observations("owned"), {"REPORT.calls": 1, "REPORT.fallback": []})

    def test_partial_accessor_shapes_use_full_but_platform_interfaces_do_not(self):
        for profile in ("restricted", "java-owners"):
            self.assertTrue(self.commands(profile)[1][-1].is_file())
            self.assertNotIn(profile, profiles.INCLUDES)
            self.assertEqual(profile in profiles.PARTIAL, profile == "restricted")

    def test_indexed_inner_members_are_safe_while_the_dynamic_callable_warns(self):
        def decision(site, index, owner, signature, route, risk):
            return (f"i: OuterLocal.kt:{site} Reflekt decision {index} KOTLIN|kotlin.reflect.{owner}|"
                    f"kotlin.reflect.{owner}|{signature}|false {route} risk={risk}")

        def warning(site, name):
            return f"i: OuterLocal.kt:{site} Reflekt REPORT: {name} (indexed operation may require JVM fallback)"

        expected_value = profiles.PROFILES["outer-local"][-1]
        self.assertEqual(expected_value, "outer.local|ABC/local|ABC/local|[[(true, [VALUE])], [(true, [INSTANCE])]]")
        for rows in ("[[], []]", "[[(false, [VALUE])], [(false, [INSTANCE])]]",
                     "[[(true, [VALUE])], [(true, [VALUE])]]"):
            altered = "outer.local|ABC/local|ABC/local|" + rows
            self.assertEqual(audit.sample(altered, expected_value), altered)

        control = "\n".join([
            "i: Reflekt compilation report: calls=8 constants=0 direct=0 standard=2 "
            "indexed=6 fallback=0 unsupported=0 supportedCoverage=100.0%",
            decision("19:61", 1, "KCallable", "GET|name|0||kotlin.String", "Standard", "false"),
            decision("19:41", 2, "KClass", "GET|members|0||kotlin.collections.Collection", "Indexed", "false"),
            decision("20:43", 3, "KCallable", "GET|parameters|0||kotlin.collections.List", "Indexed", "true"),
            warning("20:43", "parameters"),
            decision("20:25", 4, "KCallable", "FUNCTION|callBy|0|kotlin.collections.Map|*", "Indexed", "true"),
            warning("20:25", "callBy"),
            decision("22:15", 5, "KClass", "GET|constructors|0||kotlin.collections.Collection", "Indexed", "true"),
            warning("22:15", "constructors"),
            decision("23:18", 6, "KCallable", "GET|isFinal|0||kotlin.Boolean", "Indexed", "true"),
            warning("23:18", "isFinal"),
            decision("23:34", 7, "KCallable", "GET|parameters|0||kotlin.collections.List", "Indexed", "true"),
            warning("23:34", "parameters"),
            decision("23:54", 8, "KParameter", "GET|kind|0||kotlin.reflect.KParameter.Kind", "Standard", "false"),
        ])
        expected = ["20:25 callBy", "20:43 parameters", "22:15 constructors", "23:18 isFinal", "23:34 parameters"]
        self.assertEqual(reports.observations("outer-local", control), {"REPORT.fallback": expected})
        warning_only = control + "\n" + warning("19:41", "members")
        altered = warning_only.replace("Indexed risk=false", "Indexed risk=true")
        self.assertEqual(reports.risks(altered, "outer-local"), ["19:41 members", *expected])
        for bad in (warning_only, altered.replace("KClass", "KType"), altered.replace("19:41", "19:61"),
                    altered.replace("GET|members", "FUNCTION|members"),
                    altered.replace("KParameter.Kind", "Any"), altered.replace("23:34", "20:43"),
                    altered.replace("kotlin.collections.Collection", "kotlin.Any")):
            with self.assertRaises(ValueError):
                reports.risks(bad, "outer-local")

    def test_literal_diagnostic_anchors_still_point_at_the_expected_calls(self):
        for profile, (signatures, _) in reports.SOURCE_CONTRACTS.items():
            source = reports.report_source(profile).read_text().splitlines()
            for (row, col), (_, signature) in signatures.items():
                name = signature.split("|")[1]
                if name == "typeOf":
                    self.assertRegex(source[row - 1][col - 2:], r"^[ (]typeOf<")
                else:
                    self.assertEqual(source[row - 1][col - 2:col + len(name) - 1], "." + name, (profile, signature))
        for profile, warnings in reports.WARNINGS.items():
            anchors = warnings + reports.SAFE_SITES.get(profile, [])
            self.assertEqual(len(set(anchors)), len(anchors), profile)
            filename = profiles.units(profile)[-1] + ".kt"
            source = (profiles.FIXTURES / filename).read_text().splitlines()
            for item in anchors:
                if " " not in item:
                    continue
                position, name = item.split()
                row, col = map(int, position.split(":"))
                self.assertEqual(source[row - 1][col - 2:col + len(name) - 1], "." + name, (profile, item))

    def test_module_queries_and_declarations_share_a_single_invocation(self):
        oracle, plugin = self.commands("module")
        self.assertEqual(passes("module"), 1)
        self.assertEqual(profiles.units("module"), ["ModuleQueries"])
        self.assertEqual(oracle[-2:], plugin[-2:])
        self.assertEqual([p.name for p in plugin[-2:]], ["ModuleTypes.kt", "ModuleQueries.kt"])
        self.assertTrue(all(p.is_file() for p in plugin[-2:]))
        self.assertNotIn("module", profiles.PARTIAL)
        self.assertNotIn("module", profiles.INCLUDES)

    def test_generic_accessors_use_fallback_only_for_reified_code(self):
        for profile in ("generic-key", "reified"):
            oracle, plugin = self.commands(profile)
            self.assertTrue(plugin[-1].is_file())
            self.assertEqual(oracle[-1], plugin[-1])
            self.assertNotIn(profile, profiles.INCLUDES)
            self.assertEqual(profile in profiles.PARTIAL, profile == "reified")

    def test_wide_signature_keeps_its_last_projection_and_replay_identity(self):
        generated = profiles.GENERATORS["MatrixQueries"]()
        self.assertIn("T0, T1, T2", generated)
        self.assertIn("T62, T63>", generated)
        self.assertEqual(generated.count(": Shape"), 8)
        shapes = ", ".join(["Array<Int>", "Array<String?>"] * 32)
        self.assertIn(f"typealias Shape = Matrix<{shapes}>", generated)
        with tempfile.TemporaryDirectory() as work:
            folder = Path(work)
            (folder / "MatrixQueries.kt").write_text(generated.replace("T62, T63", "T62, T62"))
            with self.assertRaisesRegex(ValueError, "generated source"):
                evidence.replay(folder, "wide-signature", "control")

    def test_sharded_and_local_runs_pin_the_fixture_inputs_and_observers(self):
        import compiler_profile_control as controls

        local = profiles.source_hashes()
        sharded = controls.sources()
        self.assertLessEqual(local.items(), sharded.items())
        required = {profiles.CATALOG, profiles.ADAPTER, profiles.SERVICE, *profiles.ADDITIONAL_SOURCES.values(),
                    *profiles.LIBRARIES.values(), *profiles.FIXTURES.glob("*.kt")}
        for source in required:
            self.assertIn(source.relative_to(profiles.ROOT).as_posix(), local)
        for name in ("audit", "profile_inputs", "profile_diagnostics", "observability"):
            self.assertIn(f"integration/compiler_{name}.py", local)
        for name in ("profile_control", "profile_evidence", "profile_routes", "profile_shards", "shards"):
            self.assertIn(f"integration/compiler_{name}.py", sharded)

    def test_fixture_expectations_must_not_substitute_for_an_empty_compiler_log(self):
        for name in profiles.PROFILES:
            if reports.observations(name):
                with self.subTest(name=name), self.assertRaises(ValueError):
                    reports.observations(name, "")

    def test_scope_keeps_exact_and_prefix_rules_in_one_plugin_option(self):
        oracle, plugin = self.commands("scope")
        option = "plugin:io.heapy.reflekt:indexIncludes="
        self.assertFalse(any(str(arg).startswith(option) for arg in oracle))
        value, = [arg.removeprefix(option) for arg in plugin if str(arg).startswith(option)]
        names = value.split("|")
        self.assertEqual(len(names), len(set(names)))
        self.assertIn("boundary.Nodes.*", names)
        self.assertIn("boundary.Selected", names)
        self.assertNotIn("boundary.Selected.Outside", names)
        self.assertNotIn("boundary.skipped", names)

    def test_dispatch_and_extension_warnings_need_matching_positions_and_signatures(self):
        actor = "kotlinx.reflect.lite.KAction"

        def report(position, signature):
            return "\n".join((
                "i: Reflekt compilation report: calls=2 constants=1 direct=0 standard=0 "
                "indexed=0 fallback=0 unsupported=1 supportedCoverage=50.0%",
                "i: Dispatch.kt:15:33 Reflekt decision 1 KOTLIN|kotlin.reflect.KClass|kotlin.reflect.KClass|"
                "GET|isFinal|0||kotlin.Boolean|false Constant risk=false",
                f"i: Dispatch.kt:{position} Reflekt decision 2 LITE|{signature}|false Unsupported risk=true",
                f"i: Dispatch.kt:{position} Reflekt REPORT: invoke (unsupported operation requires JVM reflection)",
            ))

        member = f"{actor}|{actor}|FUNCTION|invoke|0||kotlin.Int"
        extension = f"kotlinx.reflect.lite|{actor}|FUNCTION|invoke|0|kotlin.Int|kotlin.Int"
        read = reports.unsupported_warnings
        self.assertEqual(read(report("16:27", member), "dispatch"), ["16:27 invoke"])
        self.assertEqual(read(report("17:28", extension), "dispatch"), ["17:28 invoke"])
        for bad in (report("16:27", extension), report("17:28", member),
                    report("16:27", member.replace("kotlin.Int", "kotlin.Long"))):
            with self.assertRaises(ValueError):
                read(bad, "dispatch")

    def test_compound_warnings_require_distinct_occurrences_of_each_accessor(self):
        summary = ("i: Reflekt compilation report: calls=4 constants=1 direct=0 standard=0 "
                   "indexed=0 fallback=0 unsupported=3 supportedCoverage=25.0%")
        actor = "LITE|kotlinx.reflect.lite.foreign||"
        get = actor + "GET|uses|0||kotlin.Int|false"
        put = actor + "SET|uses|0|kotlin.Int|kotlin.Unit|false"
        anchor = ("i: Compound.kt:15:29 Reflekt decision 4 KOTLIN|kotlin.reflect.KClass|kotlin.reflect.KClass|"
                  "GET|isFinal|0||kotlin.Boolean|false Constant risk=false")
        lines = [summary]
        for i, (op, label) in enumerate(((get, "get"), (put, "set"), (get, "get #2")), 1):
            lines.append(f"i: Compound.kt:13:19 Reflekt decision {i} {op} Unsupported risk=true")
            lines.append(f"i: Compound.kt:13:19 Reflekt REPORT: uses (unsupported operation requires JVM reflection, {label})")
        text = "\n".join([*lines, anchor])
        read = reports.compound_warnings
        self.assertEqual(read(text), ["13:19 uses get", "13:19 uses get #2", "13:19 uses set"])
        for bad in (text.replace("get #2", "get"), text.replace("get #2", "set #2"),
                    text.replace("get #2", "get #3"), text.replace(put, get), text.replace("13:19", "12:5"),
                    text.replace(lines[-1], ""), text.replace("15:29", "15:31"), text.replace("uses", "another")):
            with self.assertRaises(ValueError):
                read(bad)

    def test_the_consumed_lookup_keeps_its_public_call_count(self):
        def report(missing=None):
            calls = []
            for line, column, name in sorted(reports.link_sites()):
                if (line, column) == missing:
                    continue
                calls.append(f"i: Links.kt:{line}:{column} Reflekt decision {len(calls) + 1} "
                             f"KOTLIN|kotlin.reflect.KCallable|kotlin.reflect.KCallable|GET|{name}|0||kotlin.String|false "
                             "Standard risk=false")
            size = len(calls)
            return "\n".join([f"i: Reflekt compilation report: calls={size} constants=0 direct=0 standard={size} "
                              "indexed=0 fallback=0 unsupported=0 supportedCoverage=n/a", *calls])

        self.assertEqual(reports.link_call_count(report()), 25)
        self.assertEqual(reports.link_call_count(report((33, 55))), 24)
        for bad in (report((33, 74)), report((32, 57)), report((22, 68)), report().replace("calls=25", "calls=24"),
                    report().replace("33:55", "33:74"), report().replace("GET|name|", "GET|value|")):
            with self.assertRaises(ValueError):
                reports.link_call_count(bad)

    def test_identical_calls_cannot_exchange_or_lose_their_public_warning(self):
        source = (profiles.FIXTURES / "Creation.kt").read_text().splitlines()
        calls = [(i, s.index("createInstance") + 1) for i, s in enumerate(source, 1)
                 if "::class.createInstance" in s]

        def report(risky, anchors=calls):
            rows = [f"i: Reflekt compilation report: calls={len(anchors)} constants=0 direct=0 standard=0 "
                    f"indexed={len(anchors)} fallback=0 unsupported=0 supportedCoverage=100.0%"]
            for index, (line, col) in enumerate(anchors, 1):
                prefix = f"i: Creation.kt:{line}:{col} Reflekt"
                risk = "true" if index == risky else "false"
                rows.append(f"{prefix} decision {index} KOTLIN|kotlin.reflect.full|kotlin.reflect.KClass|"
                            f"FUNCTION|createInstance|1||*|false Indexed risk={risk}")
                if index == risky:
                    rows.append(f"{prefix} REPORT: createInstance (indexed operation may require JVM fallback)")
            return reports.risks("\n".join(rows), "creation-full")

        self.assertEqual(report(0), [])
        self.assertNotEqual(report(1), report(2))
        with self.assertRaisesRegex(ValueError, "Unexpected source call or signature"):
            report(1, calls[:-1])
