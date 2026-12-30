import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

from stress import verify_incremental
from sync_consumer import sync


class ConsumerTest(unittest.TestCase):
    def setUp(self):
        work = tempfile.TemporaryDirectory()
        self.addCleanup(work.cleanup)
        self.root = Path(work.name)
        self.source = self.root / "integration"
        self.project = self.root / "build/consumer-2.5.0"
        (self.source / "scenarios").mkdir(parents=True)
        (self.source / "scenarios/TypeShapes.kt").touch()
        (self.source / "settings.gradle.kts").write_text('include("app")')
        (self.source / "build").mkdir()
        (self.source / "build/Ignored.kt").touch()

    def test_removed_sources_and_generated_modules_never_survive_a_copy(self):
        sync(self.project, self.root)
        self.assertTrue((self.project / "scenarios/TypeShapes.kt").exists())
        self.assertFalse((self.project / "build").exists())
        (self.source / "scenarios/TypeShapes.kt").unlink()
        (self.project / "scenarios/Generated.kt").touch()
        (self.project / "settings.gradle.kts").write_text('include("old")')
        (self.project / "old").mkdir()
        (self.project / "old/build.gradle.kts").touch()
        (self.project / "scenarios/build").mkdir()
        (self.project / "scenarios/build/state").touch()
        (self.project / ".gradle").mkdir()
        sync(self.project, self.root)
        self.assertFalse(list(self.project.rglob("*.kt")))
        self.assertEqual('include("app")', (self.project / "settings.gradle.kts").read_text())
        self.assertFalse((self.project / "old").exists())
        self.assertTrue((self.project / ".gradle").is_dir())
        self.assertTrue((self.project / "scenarios/build/state").is_file())

    def test_only_disposable_project_directories_can_be_pruned(self):
        self.project.parent.mkdir()
        self.project.symlink_to(self.source)
        for folder in (self.source, self.project.parent / "repo", self.project):
            with self.subTest(folder=folder), self.assertRaises(ValueError):
                sync(folder, self.root)
        self.assertTrue((self.source / "scenarios/TypeShapes.kt").is_file())

    def test_legacy_mismatch_must_name_the_exact_classpath_root_and_service(self):
        for script in ("sync_consumer.py", "index-compatibility.sh"):
            shutil.copy2(Path(__file__).with_name(script), self.source)
        (self.source / "minimal/src/main/kotlin").mkdir(parents=True)
        contract = self.root / "shared/io/heapy/reflekt/contract/IndexFormat.kt"
        contract.parent.mkdir(parents=True)
        contract.write_text("const val VERSION = 30\n")
        wrapper = self.root / "gradlew"
        wrapper.write_text("""#!/usr/bin/env bash
set -eu
for arg in "$@"; do
    if [[ "$arg" == -Plegacy=* ]]; then owner=${arg#*=}; fi
done
service=$EXPECTED
if [[ "$owner" == "../empty" ]]; then
    fixture="$2/minimal/src/main/kotlin/DirectoryCase.kt"
    if grep -Fq "format = 30," "$fixture"; then
        echo 'Fixed and dynamic directory control passed'
        exit 0
    fi
    actual=unversioned
    if grep -Fq "format = 29," "$fixture"; then actual=29; fi
    if grep -Fq "format = 31," "$fixture"; then
        if [[ "$REPLACE" == future && "$WITH" == linked ]]; then exit 0; fi
        actual=31
        if [[ "$REPLACE" == future ]]; then actual=$WITH; fi
    fi
    provider=$(awk '/^class ReflektIndex_/ {print $2}' "$fixture")
    echo '> Task :minimal:indexReflekt FAILED'
    echo "Reflekt index format mismatch in frozen/$provider. Expected 30, found $actual."
    exit 1
fi
expected=30
if [[ "$owner" == "$REPLACE" ]]; then owner=$WITH; service=$SERVICE; expected=$VERSION; fi
echo "> Reflekt index format mismatch in $(cd "$2/minimal" && pwd -P)/$owner ($service). Expected $expected, found unversioned."
exit 1
""")
        wrapper.chmod(0o755)
        service = "META-INF/services/io.heapy.reflekt.ReflektIndex"
        mutations = [
            ("", "", "", "30"),
            ("legacy", "legacy", service, "28"),
            ("legacy", "stale", service, "30"),
            ("legacy", "legacy.jar", service, "30"),
            ("legacy.jar", "legacy.jar.old", service, "30"),
            ("legacy", "legacy", service + ".other", "30"),
            ("future", "linked", service, "30"),
            ("future", "29", service, "30"),
        ]
        for source, replacement, descriptor, version in mutations:
            with self.subTest(source=source, replacement=replacement, descriptor=descriptor, version=version):
                result = subprocess.run(["bash", "integration/index-compatibility.sh"], cwd=self.root,
                                        env=dict(os.environ, REPLACE=source, WITH=replacement, SERVICE=descriptor,
                                                 EXPECTED=service, VERSION=version),
                                        capture_output=True, text=True)
                self.assertEqual(not source, result.returncode == 0, result.stdout + result.stderr)


class ConsumerEvidenceTest(unittest.TestCase):
    format_error = "e: Reflekt index format mismatch in compile classpath. Expected 31, found -1."
    adapter_error = "e: Reflekt runtime mismatch. Missing or ambiguous helper indexedContextParameters."
    parent_error = "e: Reflekt runtime mismatch. Missing or ambiguous function io.heapy.reflekt.types.linkedSuperclasses."

    def setUp(self):
        work = tempfile.TemporaryDirectory()
        self.addCleanup(work.cleanup)
        self.root = Path(work.name)
        self.folder = self.root / "consumer fixture"
        self.folder.mkdir()

    def run_guard(self, name, *args, subject=None, **env):
        script = Path(__file__).with_name("consumer-evidence.sh").resolve()
        return subprocess.run(["bash", "-euo", "pipefail", "-c", 'source "$1"; shift; "$@"',
                               "guard", script, name, subject or self.folder, *args], cwd=self.root,
                              text=True, capture_output=True, env=dict(os.environ, **env))

    def test_projected_and_suspend_results_need_exact_values_and_multiplicity(self):
        log = self.folder / "result.log"
        for version in ("2.4.21", "2.5.0"):
            for name, count in (("oracle", 1), ("probe", 1), ("all", 2)):
                def verify(rows):
                    log.write_text("\n".join(rows) + "\n")
                    return self.run_guard("check_arrays_and_suspend", log, str(count),
                                          subject=name, version=version).returncode

                erased = name == "oracle" and version == "2.5.0"
                array = "Object" if erased else "String"
                bounded = "IllegalArgumentException" if erased else "java.lang.Integer[]"
                absent = "Text(text=null)" if name == "oracle" else "null"
                load = "java.lang.IllegalArgumentException/null" if name == "oracle" else "Text(text=generic7)"
                rows = [f"projected-vararg 1/java.lang.{array}[]/0 3/java.lang.{array}[]/0 {bounded}"]
                for path in ("pos", "map", "raw"):
                    rows += [f"F16 absent.{path} false enter;={absent}", f"F17 load.{path} false enter;init;={load}"]
                rows *= count
                with self.subTest(version=version, name=name):
                    self.assertEqual(0, verify(rows))
                    self.assertNotEqual(0, verify(rows[1:]))
                    self.assertNotEqual(0, verify(rows + [rows[-1]]))
                    for i in (0, 3, 6):
                        self.assertNotEqual(0, verify(rows[:i] + [rows[i] + " wrong"] + rows[i + 1:]))
                    self.assertNotEqual(0, verify(rows[:3] + [rows[1]] + rows[4:]))

    def test_dependency_edit_requires_both_rejections_and_exact_source_invalidation(self):
        wrapper = self.root / "gradlew"
        wrapper.write_text('''#!/usr/bin/env bash
set -eu
[[ "$*" == *-PlocalCatalog* ]] || exit 92
if [[ "$*" == *:app:clean* ]]; then
    [[ "$*" == *:library:clean* ]] || exit 93
    echo "$CLEAN"
else
    dir="$2/build/reports/kotlin-build"
    mkdir -p "$dir"
    echo "$REPORT" > "$dir/latest.txt"
    touch -t 200001010000 "$2/started"
    echo "$INCREMENTAL"
fi
exit 1
''')
        wrapper.chmod(0o755)
        edit = "    library/src/catalog/Catalog.kt <- modified\n"
        query = "    app/src/main/kotlin/Query.kt <- dirty member\n"
        reason = "Incompatible helper indexedContextParameters"
        message = f"e: Reflekt runtime mismatch. {reason}."
        valid = dict(INCREMENTAL=message, CLEAN=message, REPORT=edit + query)

        def verify(**changes):
            return self.run_guard("verify_broken_link", "2.5.0", "wrong", reason,
                                  "-PlocalCatalog", "library/Catalog", "app/Query", **{**valid, **changes})

        control = verify()
        self.assertEqual(0, control.returncode, control.stdout + control.stderr)
        for report in (edit, query, edit + query + query.replace("Query", "Other"),
                       edit + query + "Non-incremental compilation"):
            self.assertNotEqual(0, verify(REPORT=report).returncode)
        self.assertNotEqual(0, verify(INCREMENTAL=self.adapter_error).returncode)
        self.assertNotEqual(0, verify(CLEAN=self.adapter_error).returncode)

    def test_snapshot_requires_actual_providers_in_both_modules(self):
        (self.folder / "output.log").write_text("handlers=ok\n")
        providers = []
        for module in ("app", "lib"):
            build = self.folder / module / "build"
            files = build / "reflekt/main"
            service = files / "META-INF/services/io.heapy.reflekt.index.ReflektIndex"
            directory = files / "io/heapy/reflekt/generated/package/Directory.class"
            provider = build / "classes/kotlin/main/sample/ReflektIndex_Owner.class"
            for file in (service, directory, provider, provider.with_name("Owner.class")):
                file.parent.mkdir(parents=True, exist_ok=True)
                file.write_text(module + "\n")
            providers.append(provider)
        snapshot = self.run_guard("consumer_snapshot")
        self.assertEqual(0, snapshot.returncode, snapshot.stderr)
        for provider in providers:
            self.assertIn(str(provider), snapshot.stdout)
            renamed = provider.rename(provider.with_name("OtherIndex_Owner.class"))
            for nested in (False, True):
                if nested:
                    provider.with_name("ReflektIndex_Owner$register$1.class").touch()
                with self.subTest(provider=provider, nested=nested):
                    result = self.run_guard("consumer_snapshot")
                    self.assertNotEqual(0, result.returncode, result.stdout)
                    self.assertIn(provider.parents[5].name, result.stderr)
            renamed.rename(provider)
        result = self.run_guard("consumer_snapshot")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual(2, result.stdout.count("ReflektIndex_Owner$register$1.class"))

    def test_runtime_mismatch_requires_a_diagnostic_instead_of_a_crash(self):
        wrapper = self.root / "gradlew"
        wrapper.write_text('''#!/usr/bin/env bash
case "$*" in
    *-PbadFormat*) echo "$FORMAT" ;;
    *-PmissingAdapter*) echo "$ADAPTER" ;;
    *-PambiguousParent*) echo "$PARENT" ;;
    *-PincompatibleIndex=index*) echo "$SINK" ;;
    *-PincompatibleIndex=metadata*) echo "$BUILDER" ;;
    *) exit 92 ;;
esac
exit 1
''')
        wrapper.chmod(0o755)
        valid = dict(FORMAT=self.format_error, ADAPTER=self.adapter_error, PARENT=self.parent_error,
                     SINK="e: Reflekt runtime mismatch. Incompatible method IndexSink.addType.",
                     BUILDER="e: Reflekt runtime mismatch. Incompatible method MetadataBuilder.plainParameter.")
        control = self.run_guard("verify_runtime_compatibility", "2.5.0", **valid)
        self.assertEqual(0, control.returncode, control.stdout + control.stderr)
        for key, message in valid.items():
            invalid = [message.replace("e: ", "e: java.lang.IllegalStateException: "), message[3:], ""]
            invalid.extend(message + "\n" + crash for crash in (
                "Internal compiler error", "BackendException", "IrGenerationExtensionException",
                "exception: java.lang.IndexOutOfBoundsException", "Exception in thread",
                "Exception while analyzing", "e: java.lang.IllegalStateException: unexpected"))
            if key == "FORMAT":
                invalid.append(message.replace("found -1.", "found -10."))
            if key == "PARENT":
                invalid.append(message.replace("linkedSuperclasses.", "linkedSupertypes."))
            if key in ("SINK", "BUILDER"):
                invalid.append(message.replace("Incompatible method", "Missing or ambiguous method"))
            for text in invalid:
                with self.subTest(key=key, text=text):
                    result = self.run_guard("verify_runtime_compatibility", "2.5.0", **{**valid, key: text})
                    self.assertNotEqual(0, result.returncode, result.stdout)


class StressTest(unittest.TestCase):
    def test_only_changed_files_are_recompiled(self):
        files = ("    stress/src/main/kotlin/Main.kt <- modified\n"
                 "    stress/src/main/kotlin/Members.kt <- modified\n")
        cases = ("members", "table")
        report = files + "Incremental compilation completed\n"
        verify_incremental(report, cases)
        for bad in (files, report.replace("Members.kt", "Other.kt"),
                    report + "    stress/src/main/kotlin/Table.kt <- modified\n"):
            with self.subTest(bad=bad), self.assertRaises(RuntimeError):
                verify_incremental(bad, cases)
