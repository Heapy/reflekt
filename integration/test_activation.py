"""Controls for the exact K2 invocations used by the generated suites."""
from pathlib import Path
import subprocess
from tempfile import TemporaryDirectory
from unittest import TestCase
from unittest.mock import patch
from zipfile import ZipFile

from fuzz.build import BuildError, KOTLIN, build, verify_bytecode
from metamorphic_bytecode import verify_paths
from optimization_matrix import PASSES, variants


def compiler_log(version, name):
    args = f"-module-name reflekt-fuzz:{name}"
    if name != "oracle":
        options = ["jvmIndex=true", "rewriteReflection=true", "mode=HYBRID"]
        off = sorted(set(PASSES) - set(variants()[name]))
        if off:
            options.append("disabledOptimizations=" + "|".join(off))
        args += " -P " + ",".join("plugin:io.heapy.reflekt:" + option for option in options)
    return (f"Compilation log for task ':{name}:compileKotlin':\n"
            f"  [KOTLIN] Kotlin compiler classpath: /a path/one.jar:/b c/kotlin-compiler-embeddable-{version}.jar\n"
            f"  Kotlin compiler args: -classpath /my dir/reflekt.jar {args} /fixture with spaces/Full0.kt\n")


class ActivationTest(TestCase):
    def setUp(self):
        temp = TemporaryDirectory(prefix="fuzz project ")
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.reports = self.root / "build/reports/kotlin-build"
        self.reports.mkdir(parents=True)
        self.modes = list(variants())

    def compile(self, version, *reports):
        def gradle(cmd, **kwargs):
            for text in reports:
                path = self.reports / f"report {len(list(self.reports.iterdir()))}.txt"
                path.write_text(text)
            return subprocess.CompletedProcess(cmd, 0, "BUILD SUCCESSFUL")

        with patch("fuzz.build.subprocess.run", gradle):
            build(self.root, version, self.modes)

    def test_require_the_requested_disablements_in_each_actual_compilation(self):
        for version in KOTLIN:
            records = {name: compiler_log(version, name) for name in ("oracle", *self.modes)}
            good = "".join(records.values())
            self.compile(version, good)
            for name in self.modes:
                other = "enabled" if name != "enabled" else "disabled"
                wrong = records[other].replace(f":{other}", f":{name}")
                with self.subTest(version=version, mode=name), self.assertRaisesRegex(BuildError, name):
                    self.compile(version, good.replace(records[name], wrong))

    def test_a_renamed_bundle_does_not_prove_its_own_compilation(self):
        target = self.root / "disabled/build/bundle/disabled.jar"
        target.parent.mkdir(parents=True)
        for modules in (("disabled",), (), ("enabled",), ("disabled", "enabled")):
            with ZipFile(target, "w") as jar:
                jar.writestr("META-INF/services/io.heapy.reflekt.index.ReflektIndex", "provider")
                for name in modules:
                    jar.writestr(f"META-INF/reflekt-fuzz_{name}.kotlin_module", b"")
            if modules == ("disabled",):
                verify_bytecode(self.root, "disabled")
            else:
                with self.subTest(modules=modules), self.assertRaisesRegex(ValueError, "Kotlin module"):
                    verify_bytecode(self.root, "disabled")

    def test_stale_mixed_duplicate_or_incomplete_reports_cannot_attest_a_build(self):
        version = KOTLIN[0]
        good = "".join(compiler_log(version, n) for n in ("oracle", *self.modes))
        self.compile(version, good)
        missing = good.replace(compiler_log(version, "enabled"), "")
        bad_version = good.replace("kotlin-compiler-embeddable-" + version, "kotlin-compiler-embeddable-" + KOTLIN[1], 1)
        for reports in ((), (good, good), (missing,), (bad_version,), (good + compiler_log(version, "enabled"),),
                        (good.replace("reflekt-fuzz:oracle", "reflekt-fuzz:enabled"),),
                        (good.replace("plugin:io.heapy.reflekt:jvmIndex=true", "plugin:other:jvmIndex=true"),),
                        (good.replace("disabledOptimizations=CONSTANT_FOLDING",
                                      "disabledOptimizations=CONSTANT_FOLDING|CONSTANT_FOLDING"),),
                        (good.replace("reflekt-fuzz:oracle", "reflekt-fuzz:oracle -P plugin:io.heapy.reflekt:jvmIndex=true"),)):
            with self.subTest(reports=len(reports)), self.assertRaises(BuildError):
                self.compile(version, *reports)


def disassembly():
    """Enabled laws with non-sequential lambda names. Only the relevant instructions are shown."""
    lines = []
    for api in ("Full", "Lite"):
        host = api + "0Kt"
        cls = "io/heapy/reflekt/runtime/ClassOperationsKt."
        member = cls + "indexedMemberTarget" if api == "Full" else "io/heapy/reflekt/lite/LiteKt.liteSingleMember"
        methods = {
            "modifiers": [cls + "indexedClassFlag"] * 2 if api == "Full" else ["kotlinx/reflect/lite/KClass.isFinal"],
            "lookup": [member],
            "throws.receiver": [member],
            "throws.argument": [member],
        }
        if api == "Full":
            methods["construct"] = [cls + "indexedConstructorTarget"]
            methods["property"] = ["kotlin/collections/CollectionsKt.listOf"]
        lines.append("public final class generated.p0." + host + " {")
        names = {law: host + "$common$" + str(i * 7) for i, law in enumerate(methods, 1)}
        for law, owner in names.items():
            lines.extend([f"  1: ldc #10 // String {law}", f"  3: new #11 // class generated/p0/{owner}"])
        for law, owner in names.items():
            lines.extend(["final class generated.p0." + owner + " {", "  Object invokeSuspend(java.lang.Object);"])
            lines.extend(f"  5: invokestatic #13 // Method {name}:()Z" for name in methods[law])
            lines.append("\n")
    lines.extend(["public final class generated.p0.ReflektIndex_ab {",
                  "  4: invokevirtual #17 // Method io/heapy/reflekt/metadata/MetadataBuilder.plainParameter:()V",
                  "  8: invokestatic #19 // Method io/heapy/reflekt/invocation/SharedReferencesKt.sharedFunctionReference:()V",
                  " 12: invokestatic #29 // Method io/heapy/reflekt/invocation/SharedReferencesKt.sharedProperty:()V"])
    return "\n".join(lines)


class LawActivationTest(TestCase):
    def test_an_enabled_binary_cannot_serve_as_any_negative_control(self):
        text = disassembly()
        verify_paths("enabled", text)
        for mode in variants():
            if mode != "enabled":
                with self.subTest(mode=mode), self.assertRaisesRegex(ValueError, mode):
                    verify_paths(mode, text)

    def test_witness_must_belong_to_the_observed_lambda_or_shared_provider(self):
        text = disassembly()
        for before, after in (
            ("String throws.receiver", "String throwsXreceiver"),
            ("String throws.argument", "String different"),
            ("// Method kotlinx/reflect/lite/KClass.isFinal:", "// Method another/KClass.isFinal:"),
            (".liteSingleMember:", ".liteSingleMemberOther:"),
            (".indexedConstructorTarget:", ".indexedSingleConstructor:"),
            (".indexedMemberTarget:", ".indexedSingleMember:"),
            (".listOf:", ".emptyList:"),
            ("invokevirtual #17", "ldc #17"),
            ("invokestatic #19", "ldc #19"),
            (".sharedProperty:", ".sharedPropertyExtra:"),
            (".ReflektIndex_ab {", ".DifferentClass {"),
        ):
            with self.subTest(marker=before), self.assertRaises(ValueError):
                verify_paths("enabled", text.replace(before, after, 1))
