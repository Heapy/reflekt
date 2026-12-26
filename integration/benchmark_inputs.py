"""One source tree and one set of published binaries per measurement."""
from contextlib import contextmanager
import hashlib
from pathlib import Path
import shutil
import subprocess
import tempfile
import xml.etree.ElementTree as xml

ROOT = Path(__file__).resolve().parents[1]
MODULES = ("core", "runtime", "lite", "dsl", "fallback", "compiler", "compiler-k250", "gradle-plugin")
LEGACY = ("runtime", "compiler", "compiler-k250", "gradle-plugin")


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
        manifest[artifact] = {"sha256": hashlib.sha256(jar.read_bytes()).hexdigest(), "bytes": jar.stat().st_size}
    return manifest


def inputs(root=ROOT):
    def git(*args):
        return subprocess.check_output(["git", *args], cwd=root, text=True).strip()
    return {"revision": git("rev-parse", "HEAD"), "dirty": bool(git("status", "--porcelain")),
            "published": published_inputs(root)}


def verify_inputs(before, root=ROOT):
    if inputs(root) != {name: before[name] for name in ("revision", "dirty", "published")}:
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
