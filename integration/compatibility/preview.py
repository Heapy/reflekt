"""Build the experimental DevKit target in a disposable checkout, with a separate repository."""
from pathlib import Path
import tempfile
from zipfile import ZipFile

from release import ROOT, checkout, gradle, require
from .matrix import EAP, KOTLIN


class PreviewUnavailable(AssertionError):
    """The preview build failed or did not publish the requested EAP target."""


def targets(jar):
    with ZipFile(jar) as archive:
        actual = archive.read("META-INF/kotlin/plugin/io.heapy.reflekt/versions.txt").decode().splitlines()
    require(actual[:len(KOTLIN)] == list(KOTLIN), f"Missing stable DevKit targets: {actual}")
    if actual != [*KOTLIN, EAP]:
        raise PreviewUnavailable(f"Unexpected DevKit targets: {actual}")
    return actual


def publish():
    (ROOT / "build").mkdir(exist_ok=True)
    work = Path(tempfile.mkdtemp(prefix="compat-preview-", dir=ROOT / "build"))
    print(f"Preview: {work}", flush=True)
    project = checkout(work / "project")
    try:
        gradle(project, work / "publication.log", f"-PreflektEapCompiler={EAP}", "publishAllPublicationsToFixtureRepository")
    except AssertionError as error:
        raise PreviewUnavailable(str(error)) from error
    repo = project / "build/repo"
    [jar] = [file for file in repo.glob("io/heapy/reflekt/reflekt-compiler-k*/*/*.jar")
             if not file.name.endswith(("-sources.jar", "-javadoc.jar"))]
    (work / "targets.txt").write_text("\n".join(targets(jar)) + "\n")
    return repo
