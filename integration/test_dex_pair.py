import hashlib
import json
from pathlib import Path
import struct
import tempfile
import unittest
from zipfile import ZipFile
import zlib

from benchmark_inputs import fingerprint
from closed_r8 import VERSION, r8_jar
from test_closed_sizes import dex
from dex_pair import (BASELINE, checked_dex, check_index, check_inputs, check_plain_dispatch, compare,
                      device_sample, run_sample, verify_release)


class DexPairTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)

    def test_corrupt_cached_shrinker_rejected_before_use(self):
        (self.root / f"r8-{VERSION}.jar").write_bytes(b"wrong R8")
        with self.assertRaisesRegex(ValueError, "R8 checksum"):
            r8_jar(self.root)

    def test_optional_call_in_a_checked_dex_is_rejected(self):
        for descriptor in (b"Lkotlin/reflect/full/KClasses;", b"Lkotlinx/reflect/lite/KClass;"):
            data = bytearray(dex())
            data[-len(descriptor):] = descriptor
            data[12:32] = hashlib.sha1(data[32:]).digest()
            struct.pack_into("<I", data, 8, zlib.adler32(data[12:]))
            archive = self.root / "app.zip"
            with ZipFile(archive, "w") as out:
                out.writestr("classes.dex", data)
            with self.assertRaisesRegex(ValueError, "Full or Lite"):
                checked_dex(archive)

    def test_plain_dispatch_does_not_retain_the_linker_or_type_graph(self):
        mapping = self.root / "mapping.txt"
        main = "ReflektBootstrap -> ReflektBootstrap:\n    1:6:void main(java.lang.String[]):0 -> main\n"
        parents = "io.heapy.reflekt.metadata.linking.MemberLinkerKt"
        graph = "io.heapy.reflekt.types.graph.TypeGraphKt"
        # Empty class records can survive method removal in R8.
        mapping.write_text(main + f"{parents} -> p:\n{graph} -> g:\n")
        check_plain_dispatch(mapping)
        for method in (f"{parents} -> p:\n    void bindParents(int) -> a\n",
                       f"    1:3:void {parents}.bindParents-LvwGXkM(int):4:4 -> main\n",
                       f"{graph} -> z:\n    2:2:boolean subtype():7 -> a\n",
                       f"    7:9:boolean {graph}.subtype():7:7 -> main\n"):
            mapping.write_text(main + method)
            with self.subTest(method=method), self.assertRaisesRegex(ValueError, "Plain dispatch retained"):
                check_plain_dispatch(mapping)
        mapping.write_text(f"{parents} -> p:\n")
        with self.assertRaisesRegex(ValueError, "Missing bootstrap"):
            check_plain_dispatch(mapping)

    def test_release_marker_binds_the_mapping_and_api_to_the_measured_dex(self):
        archive = self.root / "app.zip"
        mapping = self.root / "mapping.txt"
        body = b"ReflektBootstrap -> ReflektBootstrap:\n"
        identity = hashlib.sha256(body).hexdigest()
        header = (f"# compiler: R8\n# compiler_version: {VERSION}\n# min_api: 26\n"
                  f"# pg_map_id: {identity}\n# pg_map_hash: SHA-256 {identity}\n").encode()
        mapping.write_bytes(header + body)
        stamp = {"version": VERSION, "pg-map-id": identity, "compilation-mode": "release",
                 "backend": "dex", "r8-mode": "full", "min-api": 26}

        def write(marker):
            with ZipFile(archive, "w") as out:
                out.writestr("classes.dex", b"~~R8" + json.dumps(marker).encode() + b"\0")

        for key in stamp:
            write(dict(stamp, **{key: "changed"}))
            with self.subTest(key=key), self.assertRaisesRegex(ValueError, "R8 release"):
                verify_release(archive, mapping)
        write(stamp)
        verify_release(archive, mapping)
        for broken in (header.replace(b"compiler: R8", b"compiler: D8"),
                       header.replace(VERSION.encode(), b"old"),
                       header.replace(b"26", b"35", 1),
                       header.replace(identity.encode(), b"0" * 64, 1),
                       b"# min_api: 35\n" + header):
            mapping.write_bytes(broken + body)
            with self.subTest(header=broken), self.assertRaisesRegex(ValueError, "mapping"):
                verify_release(archive, mapping)
        mapping.write_bytes(header + body + b"swapped")
        with self.assertRaisesRegex(ValueError, "mapping"):
            verify_release(archive, mapping)

    def test_only_complete_dex_is_counted(self):
        archive = self.root / "app.zip"
        data = bytearray(dex())
        data[12:32] = hashlib.sha1(data[32:]).digest()
        struct.pack_into("<I", data, 8, zlib.adler32(data[12:]))
        with ZipFile(archive, "w") as out:
            out.writestr("classes.dex", data)
        self.assertEqual(len(data), checked_dex(archive)["bytes"])
        with ZipFile(archive, "a") as out:
            out.writestr("META-INF/services/index", "original")
            with self.assertWarns(UserWarning):
                out.writestr("META-INF/services/index", "stale")
        with self.assertRaisesRegex(ValueError, "archive"):
            checked_dex(archive)
        for index in (8, 12, 118):
            corrupt = data.copy()
            corrupt[index] ^= 1
            with ZipFile(archive, "w") as out:
                out.writestr("classes.dex", corrupt)
            with self.assertRaisesRegex(ValueError, "checksum"):
                checked_dex(archive)

    def test_rejects_empty_broken_or_repackaged_full_and_lite_jars(self):
        for entry, payload in (("nothing.txt", b"resource"), ("demo/A.class", b"oops"),
                               ("kotlin/reflect/full/KClasses.class", b"hidden"),
                               ("kotlinx/reflect/lite/KClass.class", b"hidden")):
            jar = self.root / "runtime-2.0.jar"
            with ZipFile(jar, "w") as out:
                out.writestr(entry, payload)
            with self.subTest(entry=entry), self.assertRaisesRegex(ValueError, "class file|Full|Lite"):
                check_inputs([jar], {"runtime": fingerprint(jar)}, "2.5.0", True)
        with self.assertRaisesRegex(ValueError, "mismatched published"):
            check_inputs([jar], {}, "2.5.0", True)

    def test_generated_directory_must_be_packaged_and_linked(self):
        program = self.root / "dex-pair.jar"
        entry = self.root / "entry.jar"
        service = "META-INF/services/io.heapy.reflekt.ReflektIndex"
        provider = "io/heapy/reflekt/generated/ReflektDirectory_123"
        for packaged, linked, rewritten in ((True, True, True), (False, True, True),
                                            (True, False, True), (True, True, False)):
            with ZipFile(program, "w") as app:
                app.writestr(service, provider.replace("/", ".") + "\n")
                if packaged:
                    app.writestr(provider + ".class", b"provider")
                app.writestr("dexsample/AppKt.class", b"io/heapy/reflekt/DetailsKt" if rewritten else b"raw")
            with ZipFile(entry, "w") as bootstrap:
                bootstrap.writestr("ReflektBootstrap.class", provider if linked else "unlinked")
            if packaged and linked and rewritten:
                check_index(program, entry)
            else:
                with self.assertRaisesRegex(ValueError, "linked index"):
                    check_index(program, entry)

    def test_device_must_receive_the_exact_verified_archive_before_launch(self):
        archive = self.root / "app.zip"
        archive.write_bytes(b"input")
        adb = self.root / "adb"
        adb.write_text("""#!/bin/sh
set -eu
case "$1" in
    push|pull) cp "$2" "$3" ;;
    shell)
        test "$2" = dalvikvm && test "$3" = -cp && test "$5" = ReflektBootstrap || exit 1
        test "$(cat "$4")" = input
        case "$7" in add) n=7 ;; subtract) n=-7 ;; esac
        echo "DEX result $(($6 + n))" ;;
esac
""")
        adb.chmod(0o755)
        remote = self.root / "remote.jar"
        identity = fingerprint(archive)["sha256"]
        self.assertEqual(4, len(device_sample(adb, archive, remote, identity)))
        adb.write_text(adb.read_text().replace('push|pull)', 'push) echo stale > "$3" ;; pull)'))
        with self.assertRaisesRegex(ValueError, "on device"):
            device_sample(adb, archive, remote, identity)

    def test_api_26_control_identifies_only_the_pinned_package_lookup_failure(self):
        import dex_pair as pair
        signature = ('Exception in thread "main" java.lang.NoSuchMethodError: No virtual method '
                     'getPackageName()Ljava/lang/String; in class Ljava/lang/Class; or its super classes')
        token = "1" * 64
        trace = (f"{signature}\n\tat dexsample.ReflektIndex_12.a(r8-map-id-{token}:68)\n"
                 f"\tat ReflektBootstrap.main(r8-map-id-{token}:37)\n")
        pair.verify_legacy_failure(1, trace, token)
        for code, text in ((True, trace), (1.0, trace), (1, trace.replace(signature, signature + " WRONG")),
                           (1, trace.replace("ReflektIndex_12", "ReflektIndex_impostor")), (0, trace), (2, trace), (1, trace.replace("getPackageName", "other")),
                           (1, trace.replace(token, "2" * 64, 1)), (1, trace.replace("ReflektIndex", "Other")),
                           (1, trace.replace("ReflektBootstrap", "Other")), (1, trace + "second failure\n"),
                           (1, trace + "DEX result 48\n"), (1, signature)):
            with self.subTest(code=code, trace=text), self.assertRaisesRegex(ValueError, "API 26"):
                pair.verify_legacy_failure(code, text, token)

    def test_both_devices_need_the_same_inputs_and_current_results(self):
        import dex_pair as pair
        token = "2" * 64
        trace = ('Exception in thread "main" java.lang.NoSuchMethodError: No virtual method '
                 'getPackageName()Ljava/lang/String; in class Ljava/lang/Class; or its super classes\n'
                 f'\tat dexsample.ReflektIndex_12.a(r8-map-id-{token}:68)\n'
                 f'\tat ReflektBootstrap.main(r8-map-id-{token}:37)\n')
        receipt = dict(api=26, staged="sha", before=[dict(exit=1, output=trace) for _ in range(4)],
                       after=["DEX result 48", "DEX result 34", "DEX result 2", "DEX result -12"])
        pair.verify_minimum(receipt, "sha", token)
        for changes in (dict(api=36), dict(staged="other"), dict(after=receipt["after"][:-1]),
                        dict(after=list(reversed(receipt["after"]))), dict(before=receipt["before"][:1]),
                        dict(before=[*receipt["before"][:3], dict(exit=0, output=trace)])):
            with self.subTest(changes=changes), self.assertRaises(ValueError):
                pair.verify_minimum(dict(receipt, **changes), "sha", token)
        with self.assertRaises(ValueError):
            pair.verify_minimum(receipt, "sha", "3" * 64)

    def test_argument_and_method_must_both_affect_output(self):
        sample = self.root / "sample"
        sample.write_text('#!/bin/sh\necho "DEX result 48"\n')
        sample.chmod(0o755)
        with self.assertRaisesRegex(ValueError, "subtract"):
            run_sample([sample])
        sample.write_text('#!/bin/sh\ncase "$2" in add) n=7 ;; subtract) n=-7 ;; esac\necho "DEX result $(($1 + n))"\n')
        self.assertEqual(["DEX result 48", "DEX result 34", "DEX result 2", "DEX result -12"], run_sample([sample]))

    def test_pair_requires_identical_inputs_and_execution_on_both_architectures(self):
        expected = ["DEX result 48", "DEX result 34", "DEX result 2", "DEX result -12"]
        before = {"revision": BASELINE, "shared": {"kotlin": "2.5.0", "source": "a", "r8": "b", "android": "c",
                                                   "rules": "d", "libraries": ["e"]},
                  "dex": dict(bytes=200, compressedBytes=80, classDefs=10, methodIds=12), "jvm": expected, "art": expected}
        after = dict(before, revision="a" * 40, dex=dict(before["dex"], bytes=210))
        self.assertEqual(10, compare(before, after)["bytes"]["delta"])
        with self.assertRaisesRegex(ValueError, "baseline"):
            compare(after, before)
        for field in before["shared"]:
            mismatch = dict(after, shared=dict(after["shared"], **{field: "different"}))
            with self.subTest(field=field), self.assertRaisesRegex(ValueError, "inputs"):
                compare(before, mismatch)
        for field in ("jvm", "art"):
            with self.subTest(field=field), self.assertRaisesRegex(ValueError, "execution"):
                compare(before, dict(after, **{field: before[field][:1]}))
