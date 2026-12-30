"""Producer, binary-only consumer and process boundaries of the portable retention profile."""
import json
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import compiler_audit as audit
from compiler_oracle_modes import portable_strict
from compiler_mutation.plan import VERSIONS
import compiler_profile_evidence as evidence
from compiler_profile_grade import witness
from compiler_profile_hybrid import plan_inputs
import compiler_profile_inputs as fixtures
from compiler_profile_routes import passes

NAME = "portable-binary"
FILTER = "portable-filter"
PARENTS = "portable-parents"


def messages(version):
    lines = [f"info: kotlinc-jvm {version} (JRE 17.0.21+5)"]
    for site, root in (("37:18", "Optional"), ("39:74", "OptionalLong")):
        where = f"integration/compiler_oracles/PortableReader.kt:{site}:"
        lines += [f"{where} warning: reflekt REPORT: catalogOf omits unavailable SOURCE annotation "
                  "publish.CompileOnlyMarker on domain.CompanionEntry. Add the marker to the consumer classpath to include it.",
                  f"{where} info: reflekt REPORT: catalogOf (java.util.{root} requires loading inaccessible JVM type "
                  "jdk.internal.ValueBased by name)"]
    return [*lines[:3], lines[4], lines[3]]


def stock(version):
    prefix = "integration/compiler_oracles/StockReader.kt:"
    warning = ("warning: reflekt REPORT: catalogOf omits unavailable SOURCE annotation publish.CompileOnlyMarker "
               "on domain.CompanionEntry. Add the marker to the consumer classpath to include it.")
    return [f"info: kotlinc-jvm {version} (JRE 17.0.21+5)", f"{prefix}35:17: {warning}", f"{prefix}44:16: {warning}"]


def parents(version):
    return [line.replace("StockReader", "AdderReader").replace("35:17:", "20:17:").replace("44:16:", "21:16:")
            for line in stock(version)]


READERS = ((NAME, "PortableReader", messages), (FILTER, "StockReader", stock), (PARENTS, "AdderReader", parents))


def observation(version, lines, marker=False, profile=NAME):
    log = ("Reflekt mutation site 7\n" if marker else "") + "\n".join(lines) + "\n"
    logs = {"PortablePublisher": "", fixtures.PORTABLE_READERS[profile]: log}
    result = audit.observations(profile, fixtures.PROFILES[profile][-1], logs, True, version=version)
    return dict(result, caller=None)


def classpath(command):
    return command[command.index("-cp" if "-classpath" not in command else "-classpath") + 1].split(os.pathsep)


class PortableBinaries(unittest.TestCase):
    def test_external_source_marker_only_exists_while_compiling_the_producer(self):
        for name, reader, diagnostics in READERS:
            with self.subTest(profile=name):
                self.check_classpaths(name, reader, diagnostics)

    def check_classpaths(self, name, reader, diagnostics):
        self.assertIn(name, tuple(fixtures.PROFILES))
        self.assertEqual(passes(name), 2)
        path = "portable/catalog/src/jvmMain/kotlin/JvmTokens.kt"
        self.assertIn(path, fixtures.source_hashes())
        self.assertEqual(fixtures.units(name), ["PortablePublisher", reader])
        cp = dict(runtime="runtime", full="full", compiler="K2", dsl="dsl")
        for plugin in (None, "plugin.jar"):
            with self.subTest(plugin=plugin), tempfile.TemporaryDirectory() as work:
                source, = fixtures.dependencies(Path(work), name)
                self.assertEqual(source.name, "CompileOnlyMarker-external")
                commands = []

                def capture(command, log, timeout):
                    commands.append(command)
                    if log.stem == "application":
                        log.write_text(fixtures.PROFILES[name][-1] + "\n")
                    else:
                        log.write_text("\n".join(diagnostics(VERSIONS[0])) + "\n"
                                       if plugin and log.stem == reader else "")
                    return 0

                root = Path(work) / "sample"
                result = audit.observe(cp, root, name, plugin, [source], capture, Path(work) / VERSIONS[0])
                self.assertEqual(result["status"], "ok")
                first, second, runtime = commands
                self.assertIn(str(source), classpath(first))
                self.assertNotIn(str(source), classpath(second))
                self.assertNotIn(str(source), classpath(runtime))
                self.assertIn(str(root / "classes"), classpath(second))
                self.assertEqual("full" in classpath(runtime), plugin is None)
                # Compiling the runtime twice makes generatedEntry ambiguous on the second pass.
                self.assertNotIn(fixtures.CATALOG, first)
                self.assertNotIn(fixtures.ROOT / path, first)
                self.assertEqual(second[-3:-1], [fixtures.CATALOG, fixtures.ROOT / path])
                self.assertEqual("-version" in second, plugin is not None)
                for command in (first, second):
                    self.assertEqual("plugin:io.heapy.reflekt:portable=true" in command, plugin is not None)
                    self.assertEqual("plugin:io.heapy.reflekt:mode=REPORT" in command, plugin is not None)
                    self.assertNotIn("plugin:io.heapy.reflekt:jvmIndex=true", command)

    def test_strict_requires_the_same_reader_sites_and_independent_version_banner(self):
        for v in VERSIONS:
            for name, _, diagnostics in READERS:
                lines = diagnostics(v)
                errors = 4 if name == NAME else 2
                report = "\n".join(lines) + "\n"
                strict = [lines[0]]
                for line in lines[1:]:
                    location, _, message = line.partition(": reflekt REPORT: ")
                    if location.endswith("warning"):
                        message = "catalogOf cannot resolve publish.CompileOnlyMarker on domain.CompanionEntry as an annotation"
                    strict.append(f"{location.rsplit(' ', 1)[0]} error: reflekt STRICT: {message}")
                transcript = "\n".join(strict) + "\n"
                self.assertEqual(portable_strict(name, v, report, transcript, 1), errors)
                for status in (0, 2, None):
                    with self.assertRaises(ValueError):
                        portable_strict(name, v, report, transcript, status)
                for bad in (strict[:-1], strict[1:], strict + [strict[-1]], [*strict, "Reflekt mutation site 5"],
                            [strict[0], *reversed(strict[1:])], [strict[0], *lines[1:]]):
                    with self.assertRaises(ValueError):
                        portable_strict(name, v, report, "\n".join(bad) + "\n", 1)
                for token in ("17.0.", "CompanionEntry", "CompileOnlyMarker", "error:", "STRICT", "Reader.kt:"):
                    with self.assertRaises(ValueError):
                        portable_strict(name, v, report, transcript.replace(token, "?"), 1)
                with self.assertRaises(ValueError):
                    portable_strict(name, v, report.replace("REPORT", "STRICT"), transcript, 1)

    def test_dedicated_consumer_is_preferred_when_restoring_binary_metadata(self):
        rows = [dict(source=["PortableJvmTokens.kt:86"], slot=0, method="restore",
                     paired=["portable", NAME, "catalog"], planned=[])]
        plan_inputs(rows, ["portable", "catalog", NAME], 1)
        self.assertEqual(rows[0]["planned"], [NAME])

    def test_only_a_repeated_loss_at_both_reported_sites_is_public_evidence(self):
        before, marked, plain = {}, {}, {}
        for v in VERSIONS:
            lines = messages(v)
            before[v] = observation(v, lines), {"PortablePublisher": [], "PortableReader": [7]}
            marked[v] = observation(v, [lines[i] for i in (0, 1, 4)], True)
            plain[v] = observation(v, [lines[i] for i in (0, 1, 4)])
        self.assertEqual(evidence.decide(before, 7, marked)["status"], "repeat")
        outcome = evidence.decide(before, 7, marked, plain)
        self.assertEqual(witness(NAME, outcome), "REPORT.portable")
        outcome["witnesses"]["REPORT.portable"][1] = ["unknown"]
        with self.assertRaises(ValueError):
            witness(NAME, outcome)
        plain[VERSIONS[-1]] = before[VERSIONS[-1]][0]
        self.assertEqual(evidence.decide(before, 7, marked, plain)["status"], "unstable")

    def test_both_adders_must_report_the_same_parent_between_the_source_warnings(self):
        source = (fixtures.FIXTURES / "AdderReader.kt").read_text().splitlines()
        lookups = []
        for parent in ("java.util.concurrent.atomic.Striped64", "java.io.Serializable"):
            pair = []
            for line, column, root in ((20, 17, "LongAdder"), (21, 16, "DoubleAdder")):
                self.assertTrue(source[line - 1][column - 1:].startswith("catalogOf("))
                self.assertIn(f"{root}::class", source[line - 1])
                pair.append(f"integration/compiler_oracles/AdderReader.kt:{line}:{column}: info: reflekt REPORT: "
                            f"catalogOf (java.util.concurrent.atomic.{root} requires loading inaccessible JVM type "
                            f"{parent} by name)")
            lookups.append(pair)
        for pair, other in (lookups, reversed(lookups)):
            before, marked, plain = {}, {}, {}
            for v in VERSIONS:
                banner, opening, closing = parents(v)
                lines = [banner, opening, *pair, closing]
                before[v] = observation(v, parents(v), profile=PARENTS), {"PortablePublisher": [], "AdderReader": [7]}
                marked[v] = observation(v, lines, True, PARENTS)
                plain[v] = observation(v, lines, profile=PARENTS)
                invalid = [lines[:i] + lines[i + 1:] for i in range(len(lines))]
                invalid += [[banner, opening, *reversed(pair), closing], [banner, opening, pair[0], other[1], closing],
                            [banner, opening, *pair, pair[1], closing], [banner, opening, *pair, *other, closing]]
                for token in ("17.0.", "AdderReader", "LongAdder", "DoubleAdder", "REPORT", "20:17", "21:16"):
                    invalid.append([line.replace(token, "?") for line in lines])
                for bad in invalid:
                    with self.subTest(version=v, messages=bad):
                        self.assertEqual(observation(v, bad, profile=PARENTS)["status"], "report_error")
            self.assertEqual(evidence.decide(before, 7, marked)["status"], "repeat")
            outcome = evidence.decide(before, 7, marked, plain)
            self.assertEqual(witness(PARENTS, outcome), "REPORT.portable")
            with self.assertRaises(ValueError):
                witness(FILTER, outcome)
            outcome["witnesses"]["REPORT.portable"][1].pop()
            with self.assertRaises(ValueError):
                witness(PARENTS, outcome)

    def test_only_complete_pairs_of_filtered_roots_with_live_markers_can_witness_a_change(self):
        source = (fixtures.FIXTURES / "StockReader.kt").read_text().splitlines()
        lookups = []
        sites = ((36, 16, "OptionalLong"), (38, 17, "OptionalDouble"), (40, 17, "OptionalInt"), (42, 16, "Optional"))
        for line, column, root in sites:
            self.assertTrue(source[line - 1][column - 1:].startswith("catalogOf("))
            self.assertIn(f"{root}::class", source[line - 1])
            lookups.append(f"integration/compiler_oracles/StockReader.kt:{line}:{column}: info: reflekt REPORT: "
                           f"catalogOf (java.util.{root} requires loading inaccessible JVM type jdk.internal.ValueBased by name)")
        for pair in (lookups[:2], lookups[2:], lookups):
            before, marked, plain = {}, {}, {}
            for v in VERSIONS:
                banner, opening, closing = stock(v)
                lines = [banner, opening, *pair, closing]
                before[v] = observation(v, stock(v), profile=FILTER), {"PortablePublisher": [], "StockReader": [7]}
                marked[v] = observation(v, lines, True, FILTER)
                plain[v] = observation(v, lines, profile=FILTER)
                invalid = [lines[:i] + lines[i + 1:] for i in range(len(lines))]
                invalid += [[banner, opening, *reversed(pair), closing], [banner, opening, *pair, opening, closing],
                            [banner, opening, *pair, pair[-1], closing], [*lines, banner],
                            [banner, opening, lookups[1], lookups[2], closing]]
                for token in ("17.0.", "StockReader", "Optional", "ValueBased", "REPORT", "35:17", "44:16"):
                    invalid.append([line.replace(token, "?") for line in lines])
                for bad in invalid:
                    with self.subTest(version=v, messages=bad):
                        self.assertEqual(observation(v, bad, profile=FILTER)["status"], "report_error")
            self.assertEqual(evidence.decide(before, 7, marked)["status"], "repeat")
            outcome = evidence.decide(before, 7, marked, plain)
            self.assertEqual(witness(FILTER, outcome), "REPORT.portable")
            with self.assertRaises(ValueError):
                witness(NAME, outcome)
            outcome["witnesses"]["REPORT.portable"][1].pop()
            with self.assertRaises(ValueError):
                witness(FILTER, outcome)

    def test_missing_private_token_reader_is_reported_by_both_catalog_queries(self):
        before, marked, plain = {}, {}, {}
        source = (fixtures.FIXTURES / "PortableReader.kt").read_text().splitlines()
        self.assertTrue(source[36][17:].startswith("catalogOf(Published::class"))
        self.assertTrue(source[42].strip().startswith("val literal = catalogOf(Published::class"))
        self.assertTrue(source[43][9:].startswith("annotatedWith(SourceSignal::class)"))
        for v in VERSIONS:
            lines = messages(v)
            prefix = "integration/compiler_oracles/PortableReader.kt"
            lookup = "catalogOf (domain.Published requires loading inaccessible JVM type domain.HiddenSignal by name)"
            first, last = (f"{prefix}:{site}: info: reflekt REPORT: {lookup}" for site in ("37:18", "44:10"))
            complete = [lines[0], first, *lines[1:], last]
            before[v] = observation(v, lines), {"PortablePublisher": [], "PortableReader": [7]}
            marked[v] = observation(v, complete, True)
            plain[v] = observation(v, complete)
            for i in range(len(complete)):
                with self.subTest(version=v, omitted=i):
                    self.assertEqual(observation(v, complete[:i] + complete[i + 1:])["status"], "report_error")
            for invalid in ([*complete, last], [lines[0], last, *lines[1:], first],
                            [*complete[:-1], last.replace("44:10", "43:19")],
                            [*complete[:-1], last.replace("HiddenSignal", "PublicSignal")],
                            [*complete[:-1], last.replace("Published", "Alternate")]):
                self.assertEqual(observation(v, invalid)["status"], "report_error")
        self.assertEqual(evidence.decide(before, 7, marked)["status"], "repeat")
        outcome = evidence.decide(before, 7, marked, plain)
        self.assertEqual(witness(NAME, outcome), "REPORT.portable")
        outcome["witnesses"]["REPORT.portable"][1].pop()
        with self.assertRaises(ValueError):
            witness(NAME, outcome)

    def test_truncation_configuration_and_misplaced_messages_cannot_earn_credit(self):
        v = VERSIONS[0]
        banner, first, left, right, second = messages(v)
        missing = [banner, first, second]
        for lines in ([], [first, second], [banner], [banner, first], [banner, second], [banner, second, second],
                      [*missing, left], [*missing, right], [*missing, left, left], [*missing, banner],
                      [banner.replace(v, VERSIONS[-1]), first, second], [banner.replace("17.", "21."), first, second],
                      [banner, first.replace("REPORT", "HYBRID"), second], [banner, first, second.replace("39:74", "39:22")],
                      [banner, first.replace("PortableReader", "Another"), second], [*missing, left.replace("info", "warning")],
                      [banner, first, left, right.replace("OptionalLong", "Optional"), second]):
            with self.subTest(lines=lines):
                self.assertEqual(observation(v, lines)["status"], "report_error")

    def test_replay_validates_the_actual_compiler_options_even_with_complete_logs(self):
        for name, reader, diagnostics in READERS:
            with self.subTest(profile=name):
                self.check_commands(name, reader, diagnostics)

    def check_commands(self, name, reader, diagnostics):
        def capture(command, log, timeout):
            log.write_text({reader: "\n".join(diagnostics(v)) + "\n",
                            "application": fixtures.PROFILES[name][-1] + "\n"}.get(log.stem, ""))
            return 0

        v = VERSIONS[0]
        cp = dict(runtime="runtime", full="full", compiler="K2", dsl="dsl")
        with tempfile.TemporaryDirectory() as work, patch.object(evidence, "execute", capture):
            root = Path(work) / v
            folder = root / "control"
            evidence.record(cp, folder, name, "plugin.jar", root)
            self.assertIsNone(evidence.verify_commands(folder, name, "control"))
            file = folder / "processes.json"
            original = file.read_text()
            report = "plugin:io.heapy.reflekt:mode=REPORT"
            for phase, option in ((0, report), (1, report), (1, "-version"), (1, "-nowarn"), (1, "-Xwarning-level=all:disabled")):
                with self.subTest(phase=phase, option=option):
                    commands = json.loads(original)
                    flags = commands[phase][2]
                    if option in (report, "-version"):
                        flags.remove(option)
                    else:
                        flags.append(option)
                    file.write_text(json.dumps(commands))
                    with self.assertRaisesRegex(ValueError, "portable"):
                        evidence.verify_commands(folder, name, "control")
