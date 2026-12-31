import os
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

from compiler_oracle_modes import (
    CLEAN_CATALOGS, catalog_report, check_strict, compare, mode_contract, mode_profiles, options, quiet_output, strict_command,
)
from compiler_profile_diagnostics import CHECKED_PROFILES, SAFE_SITES, WARNINGS, observations
from compiler_profile_inputs import ADAPTER_PROFILES, PORTABLE_PROFILES, PROFILES, units
from optimization_matrix import PASSES


REPORT = """info: reflekt compilation report: calls=1 constants=0 direct=0 standard=0 indexed=1 fallback=0 unsupported=0 supportedCoverage=100.0%
Query.kt:2:8: info: reflekt decision 1 KOTLIN|kotlin.reflect.KClass|kotlin.reflect.KClass|GET|members|0||kotlin.collections.Collection|false Indexed risk=true
Query.kt:2:8: info: reflekt REPORT: members (indexed operation may require JVM fallback)
"""
STRICT = "Query.kt:2:8: error: reflekt STRICT: members (indexed operation may require JVM fallback)\n"


class OracleModesTest(unittest.TestCase):
    def test_indexed_properties_add_one_warning_without_changing_direct_reads(self):
        name = "shelf-views"
        enabled = {"application": PROFILES[name][-1], **observations(name)}
        indexed = mode_contract(name, "disabled")
        warning = "32:27 declaredMemberProperties (indexed operation may require JVM fallback)"
        self.assertNotIn(warning, enabled["REPORT.fallback"])
        self.assertEqual(indexed, {**enabled, "REPORT.fallback": sorted([*enabled["REPORT.fallback"], warning])})
        self.assertEqual(mode_contract(name, "enabled"), enabled)
        self.assertEqual(observations(name)["REPORT.fallback"], enabled["REPORT.fallback"])
        self.assertEqual(mode_contract("unindexed-members", "disabled"), mode_contract("unindexed-members", "enabled"))

    def test_only_complete_catalogs_expect_no_diagnostics_in_either_policy(self):
        self.assertEqual(CLEAN_CATALOGS, PORTABLE_PROFILES - {"portable-binary", "portable-filter", "portable-parents"})
        self.assertFalse(CLEAN_CATALOGS.intersection(mode_profiles()))
        for profile in CLEAN_CATALOGS:
            self.assertEqual(observations(profile), {})
        self.assertIn("REPORT.portable", observations("portable-binary"))
        self.assertEqual(observations("portable-filter"), {"REPORT.portable": []})
        self.assertEqual(observations("portable-parents"), {"REPORT.portable": []})
        prefix = "plugin:io.heapy.reflekt:"
        flags = ["-P", prefix + "jvmIndex=false", "-P", prefix + "portable=true"]
        end = ["-classpath", "catalog.jar", Path("TagReader.kt")]
        command = ["K2", *flags, *end]
        report = catalog_report(command)
        self.assertEqual(report, ["K2", *flags, "-P", prefix + "mode=REPORT", *end])
        self.assertEqual(options(report, False, "STRICT"), ["K2", *flags, "-P", prefix + "mode=STRICT", *end])
        self.assertEqual(command, ["K2", *flags, *end])
        for invalid in [report, [*flags[:2], *end], [*flags[2:], *end]]:
            with self.assertRaises(ValueError):
                catalog_report(invalid)
        self.assertTrue(quiet_output("Picked up JAVA_TOOL_OPTIONS: -Xmx1g\n"))
        for log in ["unexpected output", REPORT, STRICT, "warning: reflekt REPORT: omitted"]:
            self.assertFalse(quiet_output(log))

    def test_mode_choices_require_a_checked_jvm_source_contract(self):
        names = mode_profiles()
        self.assertEqual(names, sorted(set(names)))
        self.assertFalse(ADAPTER_PROFILES.intersection(names))
        self.assertNotIn("binary-slots", names)
        self.assertIn("private-table", names)
        self.assertIn("outer-local", names)
        self.assertTrue({"compatibility", "class-queries", "rejections", "creator-rows"}.issubset(names))
        for name in names:
            with self.subTest(name=name):
                self.assertIn(name, PROFILES)
                self.assertTrue(units(name))
                self.assertIsInstance(observations(name)["REPORT.fallback"], list)
                if name in CHECKED_PROFILES:
                    sites = [*WARNINGS[name], *SAFE_SITES[name]]
                    self.assertTrue(sites)
                    for site in sites:
                        self.assertRegex(site, r"^\d+:\d+ \w+$")

    def test_adapter_modes_cover_only_checked_sources_and_keep_the_bridge_in_both_policies(self):
        names = mode_profiles(adapters=True)
        self.assertEqual(names, sorted([*mode_profiles(), "facades", "lite", "lite-owners", "lite-parents"]))
        self.assertEqual(observations("lite")["REPORT.fallback"], [])
        self.assertEqual(len(observations("facades")["REPORT.fallback"]), 4)
        root = Path("mode")
        paths = os.pathsep.join(["runtime", "dsl", "lite", "bridge"])
        for profile in ADAPTER_PROFILES.intersection(names):
            report = ["K2", "-d", root / "classes", "-P", "plugin:io.heapy.reflekt:mode=REPORT",
                      "-classpath", paths, *units(profile)]
            for disabled in (True, False):
                strict = strict_command(report, root, disabled, reader=False, profile=profile)
                self.assertEqual(strict[strict.index("-classpath") + 1:], [paths, *units(profile)])
                self.assertIn("plugin:io.heapy.reflekt:mode=STRICT", strict)

    def test_strict_reader_uses_only_its_own_producer_and_preserves_unrelated_paths(self):
        root = Path("mode")
        command = ["K2", "-d", root / "classes", "-P", "plugin:io.heapy.reflekt:mode=REPORT", "-classpath"]
        common = ["stdlib.jar", str(root / "classes-extra")]
        producer = [*command, os.pathsep.join(common)]
        reader = [*command, os.pathsep.join([*common, str(root / "classes")])]
        first = strict_command(producer, root, True, reader=False)
        second = strict_command(reader, root, True, reader=True)
        self.assertEqual(first[2], root / "strict-classes")
        self.assertEqual(first[-1], producer[-1])
        self.assertEqual(second[-1].split(os.pathsep), [*common, str(first[2])])
        self.assertEqual(reader[-1].split(os.pathsep)[-1], str(root / "classes"))
        duplicated = [*reader[:-1], reader[-1] + os.pathsep + str(root / "classes")]
        for args, follow_up in [(producer, True), (reader, False), (duplicated, True)]:
            with self.assertRaisesRegex(ValueError, "producer classpath"):
                strict_command(args, root, False, reader=follow_up)
        with self.assertRaisesRegex(ValueError, "destination"):
            strict_command(first[:3] + producer[3:], root, False, reader=False)

    def test_strict_dependency_reader_cannot_reuse_report_outputs(self):
        root = Path("mode")
        name = "published-defaults"
        lib, client = root / "classes/lib", root / "classes/client"
        flags = ["-P", "plugin:io.heapy.reflekt:mode=REPORT", "-classpath"]
        first = ["K2", "-d", lib, *flags, "stdlib.jar"]
        second = ["K2", "-d", client, *flags, os.pathsep.join(["stdlib.jar", str(lib)])]
        producer = strict_command(first, root, False, reader=False, profile=name)
        reader = strict_command(second, root, False, reader=True, profile=name)
        self.assertEqual(producer[2], root / "strict-classes/lib")
        self.assertEqual(reader[2], root / "strict-classes/client")
        self.assertEqual(reader[-1].split(os.pathsep), ["stdlib.jar", str(producer[2])])
        for invalid in [first, [*second[:-1], str(client)], [*second[:-1], second[-1] + os.pathsep + str(client)]]:
            with self.assertRaises(ValueError):
                strict_command(invalid, root, False, reader=True, profile=name)

    def test_strict_replacement_never_depends_on_a_rejected_caller(self):
        root = Path("mode")
        caller, library = root / "classes/caller", root / "classes/replacement"
        flags = ["-P", "plugin:io.heapy.reflekt:mode=REPORT", "-classpath"]
        second = ["K2", "-d", library, *flags, "stdlib.jar"]
        release = strict_command(second, root, False, reader=True, profile="schema-update")
        self.assertEqual(release[2], root / "strict-classes/replacement")
        self.assertEqual(release[-1], "stdlib.jar")
        for leaked in (caller, library):
            invalid = [*second[:-1], second[-1] + os.pathsep + str(leaked)]
            with self.assertRaisesRegex(ValueError, "producer classpath"):
                strict_command(invalid, root, False, reader=True, profile="schema-update")

    def test_clean_strict_replacement_must_match_even_after_rejecting_the_caller(self):
        with TemporaryDirectory() as tmp:
            base = Path(tmp)
            (base / "strict.log").write_text("")
            (base / "classes/caller").mkdir(parents=True)
            (base / "classes/caller/Query.class").write_bytes(b"report only")
            for root in ("classes", "strict-classes"):
                library = base / root / "replacement"
                library.mkdir(parents=True)
                (library / "Policy.class").write_bytes(b"same")
            self.assertEqual(check_strict(base, "", 0, 0, module=Path("replacement")), 0)
            with self.assertRaisesRegex(ValueError, "different outputs"):
                check_strict(base, "", 0, 0)
            (base / "strict-classes/replacement/Policy.class").write_bytes(b"changed")
            with self.assertRaisesRegex(ValueError, "different outputs"):
                check_strict(base, "", 0, 0, module=Path("replacement"))

    def test_warning_free_sources_must_compile_and_match_the_executed_report_binaries(self):
        with TemporaryDirectory() as tmp:
            base = Path(tmp)
            log = base / "strict.log"
            log.write_text("")
            with self.assertRaises(ValueError):
                check_strict(base, "", 0, 0)
            for name in ("strict-classes", "classes"):
                (base / name).mkdir()
                (base / name / "Probe.class").write_bytes(b"same")
            self.assertEqual(check_strict(base, "", 0, 0), 0)
            for status, output in [(1, ""), (0, STRICT), (0, "unexpected warning")]:
                log.write_text(output)
                with self.assertRaises(ValueError):
                    check_strict(base, "", status, 0)
            log.write_text("")
            (base / "strict-classes/Probe.class").write_bytes(b"different")
            with self.assertRaises(ValueError):
                check_strict(base, "", 0, 0)
            log.write_text(STRICT)
            with self.assertRaises(ValueError):
                check_strict(base, REPORT, 0, 1)
            self.assertEqual(check_strict(base, REPORT, 1, 1), 1)

    def test_strict_requires_exact_source_severity_reason_and_no_other_failure(self):
        self.assertEqual(compare(REPORT, STRICT), 1)
        for log in ("", STRICT * 2, STRICT.replace("members", "constructors"), STRICT.replace("2:8", "2:9"),
                    STRICT.replace("error:", "info:"), STRICT.replace("indexed", "unsupported"),
                    STRICT + "exception: java.lang.IllegalStateException", STRICT + "error: unexpected"):
            with self.subTest(log=log), self.assertRaises(ValueError):
                compare(REPORT, log)
        with self.assertRaises(ValueError):
            compare(REPORT.replace("risk=true", "risk=false"), STRICT)

    def test_toggle_replaces_profile_exclusions_and_preserves_every_other_flag(self):
        prefix = "plugin:io.heapy.reflekt:"
        clean = ["K2", "-P", prefix + "mode=REPORT", "-P", prefix + "indexIncludes=Table", "-classpath", "cp"]
        original = clean[:3] + ["-P", prefix + "disabledOptimizations=QUERY_SPECIALIZATION"] + clean[3:]
        for command in (original, clean):
            self.assertEqual(options(command, False, "REPORT"), clean)
            strict = options(command, True, "STRICT")
            self.assertEqual(strict, ["K2", "-P", prefix + "mode=STRICT", "-P", prefix + "indexIncludes=Table",
                                      "-P", prefix + "disabledOptimizations=" + "|".join(PASSES), "-classpath", "cp"])
