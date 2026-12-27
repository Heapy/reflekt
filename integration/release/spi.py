"""A producer can stop exporting every provider without a clean or cache restoration."""
import argparse
from pathlib import Path
import tempfile
from xml.etree import ElementTree
from zipfile import ZipFile

from . import GROUP, KOTLIN, ROOT, VERSION, checkout, gradle, require

SERVICE = "META-INF/services/io.heapy.reflekt.index.ReflektIndex"


def payload(path):
    with ZipFile(path) as jar:
        return sorted(name for name in jar.namelist() if name.startswith("META-INF/services/"))


def resource_history(project, work):
    """Recreate removal of a legacy SPI resource in a previously published module."""
    task = ":reflekt-runtime:publishRuntimePublicationToFixtureRepository"
    service = "META-INF/services/io.heapy.reflekt.platform.PlatformFallback"

    def binaries():
        folder = project / "build/repo" / GROUP.replace(".", "/") / "reflekt-runtime" / VERSION
        metadata = ElementTree.parse(folder / "maven-metadata.xml")
        files = {}
        for record in metadata.findall("versioning/snapshotVersions/snapshotVersion"):
            classifier = record.findtext("classifier", "")
            if record.findtext("extension") == "jar" and classifier in ("", "sources"):
                suffix = ("-" + classifier if classifier else "") + ".jar"
                files[suffix] = folder / ("reflekt-runtime-" + record.findtext("value") + suffix)
        require(files.keys() == {".jar", "-sources.jar"}, f"Incomplete runtime publication in {folder}")
        return files

    clean = binaries()
    file = project / "runtime/src/main/resources" / service
    require(not file.exists(), f"Unexpected managed resource {file}")
    file.parent.mkdir(parents=True, exist_ok=True)
    file.write_text("test.OriginalProvider\n")
    try:
        gradle(project, work / "legacy-resource.log", task)
        for old in binaries().values():
            require(service in payload(old), f"Service not published in {old}")
    finally:
        file.unlink()
    gradle(project, work / "removed-resource.log", task)
    latest = binaries()
    for key, jar in latest.items():
        require(not payload(jar), f"Stale resource entries in {jar}: {payload(jar)}")
        require(jar.read_bytes() == clean[key].read_bytes(), f"Runtime archive changed after removing SPI: {jar}")


def generated_history(work: Path, repo: Path, kotlin):
    project = work / f"last-provider-{kotlin}"
    project.mkdir()
    (project / "settings.gradle").write_text(f"""
pluginManagement {{
    repositories {{
        maven {{ url = uri('{repo.as_uri()}') }}
        gradlePluginPortal()
        mavenCentral()
    }}
}}
dependencyResolutionManagement {{
    repositories {{
        maven {{ url = uri('{repo.as_uri()}') }}
        mavenCentral()
    }}
}}
rootProject.name = 'provider'
""")
    (project / "build.gradle").write_text(f"""
plugins {{
    id 'org.jetbrains.kotlin.jvm' version '{kotlin}'
    id 'io.heapy.reflekt' version '{VERSION}'
}}
""")
    (project / "gradle.properties").write_text(
        "kotlin.build.report.output=file\nkotlin.build.report.verbose=true\n")
    source = project / "src/main/kotlin/Provider.kt"
    source.parent.mkdir(parents=True)
    binary = project / "build/libs/provider.jar"

    def build(tag, *tasks):
        output = gradle(project, project / f"{tag}.log", *tasks, "jar")
        reports = list((project / "build/reports/kotlin-build").glob("*.txt"))
        require(len(reports) == 1, f"No fresh compilation report in {project}")
        report = reports[0].rename(project / f"{tag}.txt").read_text()
        if not tasks:
            require("Incremental compilation completed" in report and "Non-incremental compilation" not in report and
                    "> Task :compileKotlin\n" in output and "Provider.kt" in report, f"Unexpected invalidation in {project}")
        copy = project / f"{tag}.jar"
        copy.write_bytes(binary.read_bytes())
        return copy

    source.write_text("package sample\nclass Provider\n")
    public = build("public", "clean")
    require(SERVICE in payload(public), f"No index in {public}")
    source.write_text("package sample\ninternal class Provider\n")
    incremental = build("incremental")
    clean = build("clean", "clean")
    require(not payload(clean), f"Unexpected service in {clean}")
    require(clean.read_bytes() == incremental.read_bytes(), f"Clean and IC archives differ in {project}")
    require(not payload(incremental), f"Stale provider entries in {incremental}: {payload(incremental)}")
    source.write_text("package sample\nclass Provider\n")
    restored = build("restored")
    require(public.read_bytes() == restored.read_bytes(), f"Restored archive differs in {project}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--kotlin", choices=KOTLIN, required=True)
    version = parser.parse_args().kotlin
    repo = ROOT / "build/repo"
    require(repo.is_dir(), "Run publishAllPublicationsToFixtureRepository before testing the consumer")
    work = Path(tempfile.mkdtemp(prefix=f"spi-{version}-", dir=ROOT / "build"))
    print(f"Evidence: {work}", flush=True)
    project = checkout(work / "checkout")
    gradle(project, work / "clean.log", ":reflekt-runtime:publishRuntimePublicationToFixtureRepository")
    resource_history(project, work)
    generated_history(work, repo, version)
    print("Resource and generated provider archives match clean output")
