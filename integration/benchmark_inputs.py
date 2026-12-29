"""One source tree and one set of published binaries per measurement."""
from contextlib import contextmanager
import hashlib
import json
from math import isfinite
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
import xml.etree.ElementTree as xml

ROOT = Path(__file__).resolve().parents[1]
ORIGINAL = "b3aed5fc5fbef38a8e649a47406a275f5816a08d"
RUNTIME = ("core", "runtime", "lite", "dsl", "fallback")
MODULES = (*RUNTIME, "compiler", "compiler-k250", "gradle-plugin")
LEGACY = ("runtime", "compiler", "compiler-k250", "gradle-plugin")
CLASSPATH_PROTOCOL = 1
RUNTIME_MODULES = {f"reflekt-{name}" for name in RUNTIME} | {"runtime"}


def same(actual, expected, context):
    # Python equality treats True, 1 and 1.0 as interchangeable.
    if json.dumps(actual, sort_keys=True, allow_nan=False) != json.dumps(expected, sort_keys=True, allow_nan=False):
        raise ValueError(f"{context} differs from the original evidence")


def raw_json(path):
    def unique(pairs):
        if len(pairs) != len(dict(pairs)):
            raise ValueError(f"Duplicate key in {path}")
        return dict(pairs)

    def finite(token):
        value = float(token)
        if not isfinite(value):
            raise ValueError(f"Non-finite number in {path}")
        return value

    return json.loads(path.read_text(), object_pairs_hook=unique, parse_float=finite, parse_constant=finite)


def check_input(data, side, head, *, baseline=ORIGINAL):
    revision = baseline if side == "before" else head
    expected = set(LEGACY) if revision == ORIGINAL else {"reflekt-" + name for name in MODULES}
    published = data["published"]
    if (head in (ORIGINAL, baseline) or not re.fullmatch("[a-f0-9]{40}", head)
            or not re.fullmatch("[a-f0-9]{40}", baseline) or data.get("revision") != revision
            or data.get("dirty") is not False or "prepared" in data
            or type(data.get("classpathProtocol")) is not int or data["classpathProtocol"] != CLASSPATH_PROTOCOL
            or set(published) != expected):
        raise ValueError(f"{side} requires a clean pinned checkout and complete fixture publications")
    for name, item in published.items():
        if (set(item) != {"bytes", "sha256"} or type(item["bytes"]) is not int or item["bytes"] <= 0
                or not re.fullmatch("[a-f0-9]{64}", item["sha256"])):
            raise ValueError(f"Bad {side} publication {name}")


def fingerprint(path):
    content = path.read_bytes()
    return {"bytes": len(content), "sha256": hashlib.sha256(content).hexdigest()}


def resolved_jars(cp, application="api-benchmarks.jar"):
    paths = [Path(p) for p in cp.split(os.pathsep)]
    if application is None:
        # The handles workload uses classes directories followed by the resolved dependency JARs.
        paths = [path for path in paths if path.suffix == ".jar"]
    elif paths[0].name != application:
        raise ValueError(f"Expected {application} first on the runtime classpath")
    return [dict(name=path.name, **fingerprint(path)) for path in paths]


def verified_sizes(entries, published):
    """Keep the original size map for reporting. Never use it to identify resolved binaries."""
    sizes, modules = {}, set()
    for item in entries:
        name, size, digest = item.get("name"), item.get("bytes"), item.get("sha256")
        if (not isinstance(name, str) or not name.endswith(".jar") or Path(name).name != name or name in sizes
                or type(size) is not int or size < 0 or not isinstance(digest, str)
                or not re.fullmatch("[0-9a-f]{64}", digest)):
            raise ValueError(f"Invalid or duplicate runtime JAR {name}")
        if name.startswith(("runtime-", "reflekt-")):
            module = re.split(r"-(?=\d)", name, maxsplit=1)[0]
            if (module not in RUNTIME_MODULES or module in modules
                    or item != {"name": name, **published.get(module, {})}):
                raise ValueError(f"Unexpected or mismatched published JAR {name}")
            modules.add(module)
        sizes[name] = size
    return sizes


def published_inputs(root=ROOT):
    version = next(line.split("=", 1)[1] for line in (root / "gradle.properties").read_text().splitlines()
                   if line.startswith("version="))
    repository = root / "build/repo/io/heapy/reflekt"
    manifest = {}
    legacy = (repository / "runtime" / version).is_dir() and not (repository / "reflekt-runtime" / version).is_dir()
    artifacts = LEGACY if legacy else (f"reflekt-{module}" for module in MODULES)
    for artifact in artifacts:
        folder = repository / artifact / version
        published = version
        if version.endswith("-SNAPSHOT"):
            versions = xml.parse(folder / "maven-metadata.xml").findall("versioning/snapshotVersions/snapshotVersion")
            published, = [v.findtext("value") for v in versions
                          if v.findtext("extension") == "jar" and v.find("classifier") is None]
        jar = folder / f"{artifact}-{published}.jar"
        manifest[artifact] = fingerprint(jar)
    return manifest


def inputs(root=ROOT):
    def git(*args):
        return subprocess.check_output(["git", *args], cwd=root, text=True).strip()
    return {"revision": git("rev-parse", "HEAD"), "dirty": bool(git("status", "--porcelain")),
            "published": published_inputs(root), "classpathProtocol": CLASSPATH_PROTOCOL}


def verify_inputs(before, root=ROOT):
    if any(before.get(name) != value for name, value in inputs(root).items()):
        raise RuntimeError("The checkout or fixture binaries changed during the run. Discard these results.")


@contextmanager
def consumer(prefix, root=ROOT):
    # The fixture resolves ../repo, so each directory must be an immediate child of build.
    (root / "build").mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory(prefix=prefix, dir=root / "build") as directory:
        project = Path(directory)
        shutil.copytree(root / "integration", project, dirs_exist_ok=True,
                        ignore=shutil.ignore_patterns("build", ".gradle", ".kotlin", "__pycache__"))
        yield project
