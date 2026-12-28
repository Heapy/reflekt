"""Producer, binary-only consumer and process boundaries of the portable retention profile."""
import os
from pathlib import Path
import tempfile
import unittest

import compiler_audit as audit
from compiler_profile_hybrid import plan_inputs
import compiler_profile_inputs as fixtures
from compiler_profile_routes import passes

NAME = "portable-binary"


def classpath(command):
    return command[command.index("-cp" if "-classpath" not in command else "-classpath") + 1].split(os.pathsep)


class PortableBinaries(unittest.TestCase):
    def test_external_source_marker_only_exists_while_compiling_the_producer(self):
        self.assertIn(NAME, tuple(fixtures.PROFILES))
        self.assertEqual(passes(NAME), 2)
        path = "portable/catalog/src/jvmMain/kotlin/JvmTokens.kt"
        self.assertIn(path, fixtures.source_hashes())
        self.assertEqual(fixtures.units(NAME), ["PortablePublisher", "PortableReader"])
        cp = dict(runtime="runtime", full="full", compiler="K2", dsl="dsl")
        for plugin in (None, "plugin.jar"):
            with self.subTest(plugin=plugin), tempfile.TemporaryDirectory() as work:
                source, = fixtures.dependencies(Path(work), NAME)
                self.assertEqual(source.name, "CompileOnlyMarker-external")
                commands = []

                def capture(command, log, timeout):
                    commands.append(command)
                    if log.stem == "application":
                        log.write_text(fixtures.PROFILES[NAME][-1] + "\n")
                    else:
                        log.write_text("")
                    return 0

                root = Path(work) / "sample"
                result = audit.observe(cp, root, NAME, plugin, [source], capture, Path(work))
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
                for command in (first, second):
                    self.assertEqual("plugin:io.heapy.reflekt:portable=true" in command, plugin is not None)
                    self.assertEqual("plugin:io.heapy.reflekt:mode=REPORT" in command, plugin is not None)
                    self.assertNotIn("plugin:io.heapy.reflekt:jvmIndex=true", command)

    def test_dedicated_consumer_is_preferred_when_restoring_binary_metadata(self):
        rows = [dict(source=["PortableJvmTokens.kt:86"], slot=0, method="restore",
                     paired=["portable", NAME, "catalog"], planned=[])]
        plan_inputs(rows, ["portable", "catalog", NAME], 1)
        self.assertEqual(rows[0]["planned"], [NAME])
