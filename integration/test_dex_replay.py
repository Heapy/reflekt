"""Replaying a downloaded comparison must require the actual release archives and all three VMs."""
import hashlib
import json
from pathlib import Path
import struct
import tempfile
import unittest
from zipfile import ZipFile, ZipInfo
import zlib

from benchmark_inputs import LEGACY, MODULES, fingerprint
from closed_r8 import SHA256, VERSION
from closed_sizes import artifact, input_files
from dex_archive import FIXTURE, gradle_distribution
import dex_pair as pair
from replay import digest
from test_closed_sizes import dex

HEAD = "a" * 40
KOTLIN = "2.5.0"


def save(path, data):
    path.write_text(json.dumps(data, indent=2) + "\n")


def runs(identity=None):
    rows = []
    for value, operation, answer in pair.CASES:
        output = f"DEX result {answer}\n"
        if identity:
            output = ('Exception in thread "main" java.lang.NoSuchMethodError: No virtual method '
                      'getPackageName()Ljava/lang/String; in class Ljava/lang/Class; or its super classes\n'
                      f'\tat dexsample.ReflektIndex_b2.a(r8-map-id-{identity}:68)\n'
                      f'\tat ReflektBootstrap.main(r8-map-id-{identity}:37)\n')
        rows.append(dict(value=value, operation=operation, exit=int(bool(identity)), output=output))
    return rows


def releases(folder, legacy):
    body = b"ReflektBootstrap -> ReflektBootstrap:\n"
    if legacy:
        body += b"dexsample.ReflektIndex_b2 -> dexsample.ReflektIndex_b2:\n"
    identity = hashlib.sha256(body).hexdigest()
    header = (f"# compiler: R8\n# compiler_version: {VERSION}\n# min_api: 26\n"
              f"# pg_map_id: {identity}\n# pg_map_hash: SHA-256 {identity}\n").encode()
    (folder / "mapping.txt").write_bytes(header + body)
    stamp = {"version": VERSION, "pg-map-id": identity, "compilation-mode": "release",
             "backend": "dex", "r8-mode": "full", "min-api": 26}
    body = bytearray(dex(methods=6 if legacy else 9)) + b"~~R8" + json.dumps(stamp).encode() + b"\0"
    struct.pack_into("<I", body, 32, len(body))
    body[12:32] = hashlib.sha1(body[32:]).digest()
    struct.pack_into("<I", body, 8, zlib.adler32(body[12:]))
    with ZipFile(folder / "app.zip", "w") as archive:
        archive.writestr("classes.dex", body)
    return identity


def classpath(folder, legacy):
    program = folder / "program"
    program.mkdir(parents=True)
    provider = "dexsample/ReflektIndex_12"
    cls = b"\xca\xfe\xba\xbe"
    with ZipFile(program / "dex-pair.jar", "w") as archive:
        archive.writestr("META-INF/services/sample.ReflektIndex", provider.replace("/", "."))
        archive.writestr(provider + ".class", cls)
        archive.writestr("dexsample/AppKt.class", cls + b"io/heapy/reflekt/DetailsKt")
    with ZipFile(program / "entry.jar", "w") as archive:
        archive.writestr("ReflektBootstrap.class", cls + provider.encode())
    for name in ("annotations-13.0", "kotlin-stdlib-" + KOTLIN):
        with ZipFile(program / (name + ".jar"), "w") as archive:
            archive.writestr(ZipInfo("lib.class"), cls)
    modules = LEGACY if legacy else ["reflekt-" + name for name in MODULES]
    publications = {module: dict(sha256="b" * 64, bytes=123) for module in modules}
    for module in (["runtime"] if legacy else ["reflekt-core", "reflekt-runtime"]):
        jar = program / (module + "-2.0.0-SNAPSHOT.jar")
        with ZipFile(jar, "w") as archive:
            archive.writestr("model.class", cls)
        publications[module] = fingerprint(jar)
    return publications, input_files(sorted(program.iterdir()))


class DexReplayTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = root = Path(temp.name)
        host = dict(java='openjdk version "17.0.1"', gradle=gradle_distribution(),
                    machine="x86_64", python="3.14.4", system="Linux", node="f" * 64)
        with tempfile.TemporaryDirectory() as work:
            source = pair.fixture(Path(work))
        self.stage = {}
        for side in ("before", "after"):
            folder = root / side
            legacy = side == "before"
            published, jars = classpath(folder, legacy)
            identity = releases(folder, legacy)
            if legacy:
                self.identity = identity
            (folder / "r8.log").touch()
            shared = dict(kotlin=KOTLIN, host=host, pair="1" * 32, source=source,
                          rules=digest(FIXTURE / "rules.pro"), settings=["--release", "--min-api", "26"],
                          r8=dict(name=f"r8-{VERSION}.jar", bytes=1234, sha256=SHA256), r8Version=VERSION,
                          android=dict(name="android.jar", bytes=123, sha256="d" * 64),
                          libraries=[jar for jar in jars if jar["name"].startswith(("kotlin-", "annotations-"))])
            save(folder / "jvm.json", dict(host=host, pair=shared["pair"], side=side, jars=jars, runs=runs()))
            self.stage[side] = dict(revision=pair.BASELINE if legacy else HEAD, dirty=False, published=published,
                                    classpathProtocol=1, shared=shared, jars=jars, jvm=[r["output"].strip() for r in runs()],
                                    dex=pair.checked_dex(folder / "app.zip"), archive=artifact(folder / "app.zip"),
                                    mapping=artifact(folder / "mapping.txt"), log=artifact(folder / "r8.log"))
        self.stage_files()
        self.report = pair.inspect_pair(root, HEAD, KOTLIN)
        save(root / "report.json", self.report)
        (root / "summary.md").write_text(pair.summary(self.report))

    def stage_files(self):
        save(self.root / "staged.json", self.stage)
        for name, api in (("minimum", 26), ("pair", 36)):
            receipt = dict(api=api, staged=digest(self.root / "staged.json"), host=self.stage["after"]["shared"]["host"],
                           before=runs(self.identity if api == 26 else None), after=runs())
            save(self.root / f"art-{name}.json", receipt)

    def test_exact_inputs_and_original_report(self):
        check = pair.replay(self.root, HEAD, KOTLIN)
        self.assertEqual(self.report, check)
        self.assertEqual(check["comparison"]["methodIds"]["delta"], 3)
        for head, version in ((HEAD, "2.4.21"), (HEAD[:8], KOTLIN), ("9" * 40, KOTLIN), (pair.BASELINE, KOTLIN)):
            with self.subTest(head=head, version=version), self.assertRaises(ValueError):
                pair.replay(self.root, head, version)

    def test_rejects_stale_raw_data_or_report_even_if_its_sibling_is_unchanged(self):
        for name in ("staged.json", "report.json", "summary.md", "art-pair.json", "art-minimum.json",
                     "before/jvm.json", "after/app.zip", "before/mapping.txt", "after/r8.log",
                     "before/program/entry.jar", "after/program/reflekt-core-2.0.0-SNAPSHOT.jar"):
            with self.subTest(name=name):
                path = self.root / name
                original = path.read_bytes()
                path.write_bytes(original + b" ")
                with self.assertRaises(ValueError):
                    pair.replay(self.root, HEAD, KOTLIN)
                path.write_bytes(original)
        (self.root / "extra.json").touch()
        with self.assertRaises(ValueError):
            pair.replay(self.root, HEAD, KOTLIN)
        (self.root / "extra.json").unlink()
        (self.root / "art-pair.json").unlink()
        with self.assertRaises(ValueError):
            pair.replay(self.root, HEAD, KOTLIN)

    def test_raw_transcripts_are_bound_even_when_their_normalized_results_match(self):
        for name in ("after/jvm.json", "art-minimum.json", "art-pair.json"):
            with self.subTest(name=name):
                path = self.root / name
                original = path.read_bytes()
                log = json.loads(original)
                log["runs" if "jvm" in name else "after"][0]["output"] = "DEX result 48"
                save(path, log)
                with self.assertRaises(ValueError):
                    pair.replay(self.root, HEAD, KOTLIN)
                path.write_bytes(original)

    def test_duplicate_keys_cannot_mask_an_earlier_device_or_exit_code(self):
        for name, field, earlier in (("art-pair.json", b'"api": 36', b'"api": 26'),
                                     ("after/jvm.json", b'"exit": 0', b'"exit": 1')):
            path = self.root / name
            original = path.read_bytes()
            path.write_bytes(original.replace(field, earlier + b", " + field, 1))
            with self.subTest(name=name), self.assertRaisesRegex(ValueError, "duplicate JSON"):
                pair.inspect_pair(self.root, HEAD, KOTLIN)
            path.write_bytes(original)

    def test_mixed_execution_receipts_even_with_identical_output(self):
        for name, changes in (("after/jvm.json", dict(side="before")), ("before/jvm.json", dict(pair="2" * 32)),
                              ("art-pair.json", dict(api=26)), ("art-minimum.json", dict(staged="e" * 64))):
            with self.subTest(name=name, changes=changes):
                path = self.root / name
                original = path.read_bytes()
                save(path, dict(json.loads(original), **changes))
                with self.assertRaises(ValueError):
                    pair.inspect_pair(self.root, HEAD, KOTLIN)
                path.write_bytes(original)

    def test_shared_manifests_must_match_the_actual_fixture_and_release_tools(self):
        shared = self.stage["before"]["shared"]
        for field, value in (("r8Version", "different"), ("source", "0" * 64), ("rules", "c" * 64),
                             ("r8", dict(shared["r8"], sha256="b" * 64)), ("libraries", []),
                             ("settings", ["--debug", "--min-api", "26"]), ("android", {}), ("kotlin", "2.4.21")):
            with self.subTest(field=field):
                original = shared[field]
                for data in self.stage.values():
                    data["shared"][field] = value
                self.stage_files()
                with self.assertRaises(ValueError):
                    pair.inspect_pair(self.root, HEAD, KOTLIN)
                for data in self.stage.values():
                    data["shared"][field] = original

    def test_receipts_require_the_same_run_host_case_and_exact_success(self):
        for name in ("after/jvm.json", "art-minimum.json", "art-pair.json"):
            path = self.root / name
            original = path.read_bytes()
            for field, change in (("value", "12"), ("operation", "other"), ("exit", False),
                                  ("exit", 5), ("output", "DEX result 48\nextra\n"), ("host", "9" * 64)):
                with self.subTest(name=name, field=field):
                    receipt = json.loads(original)
                    if field == "host":
                        receipt["host"]["node"] = change
                    else:
                        receipt["runs" if "jvm" in name else "after"][0][field] = change
                    save(path, receipt)
                    with self.assertRaises(ValueError):
                        pair.inspect_pair(self.root, HEAD, KOTLIN)
                    path.write_bytes(original)

    def test_minimum_failure_must_come_from_the_mapped_index(self):
        path = self.root / "art-minimum.json"
        original = path.read_bytes()
        for count in (1, 4):
            path.write_bytes(original.replace(b"ReflektIndex_b2", b"ReflektIndex_deadbeef", count))
            with self.subTest(count=count), self.assertRaisesRegex(ValueError, "index"):
                pair.inspect_pair(self.root, HEAD, KOTLIN)

    def test_no_dirty_revisions_unpublished_jars_or_false_statistics(self):
        current = self.stage["after"]
        for key, value in (("dirty", True), ("published", {}), ("revision", "d" * 40), ("jvm", []),
                           ("dex", {**current["dex"], "bytes": 100}),
                           ("dex", {**current["dex"], "methodIds": float(current["dex"]["methodIds"])}), ("jars", current["jars"][:-1])):
            with self.subTest(key=key):
                original = current[key]
                current[key] = value
                self.stage_files()
                with self.assertRaises(ValueError):
                    pair.inspect_pair(self.root, HEAD, KOTLIN)
                current[key] = original
