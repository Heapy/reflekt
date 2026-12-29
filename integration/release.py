"""Verify independent local publications, an external application and a generated-index upgrade."""
import argparse
import json
import os
from pathlib import Path
import platform
import shutil
import subprocess
import tempfile

from gradle_distribution import CHECKSUMS, CURRENT, PORTABLE_2421, wrapper
from release import KOTLIN, ROOT, VERSION, checkout, gradle, require
from release.artifacts import compare, compiler_guides, inspect
from release.examples import consumer, portable_consumer
from release.migration import migrate, previous
from release.site import examples, links
from release.spi import generated_history, resource_history


def build(project, kotlin, portable, catalog_wrapper):
    checkout(project)
    gradle(project, project / "publication.log", "-PverifyPublication", "site", "publishAllPublicationsToFixtureRepository")
    if portable:
        gradle(project / "portable", project / "portable.log", f"-Pcompiler={kotlin}",
               ":catalog:publishAllPublicationsToFixtureRepository", wrapper=catalog_wrapper)
    repo = project / "build/repo"
    site = project / "build/site"
    pages = links(site, project / "links.json")
    require(examples(project, site) == examples(project, site / VERSION) == examples(project),
            "Generated pages differ from the tested code")
    artifacts, compilers = inspect(repo, portable, kotlin=kotlin, project=project)
    compiler_guides(artifacts, site)
    print(f"{project.name}: {pages} local references and {len(artifacts)} publication files", flush=True)
    return artifacts, compilers


def check_service_removal(work, repo, portable, kotlin, publications):
    # Re-publishing the normal runtime fixture drops the release-only Javadoc classifier.
    legacy = checkout(work / "legacy")
    shutil.copytree(repo, legacy / "build/repo")
    resource_history(legacy, work)
    require(inspect(repo, portable, kotlin=kotlin, project=repo.parent.parent) == publications,
            "SPI probe changed the clean publication")


def check_native_diagnostic(project):
    # A reused daemon can suppress the deprecation after the first build.
    message = "Using the enum type KotlinNativeBundleArtifactsTypes as an attribute value type has been deprecated."
    log = project / "native-gradle-deprecation.log"
    output = gradle(project / "portable", log, "--no-daemon", "-Pcompiler=2.4.21", ":catalog:help", failure=message)
    require("Deprecated Gradle features were used in this build, making it incompatible with Gradle 10" in output and
            "Upgrade to KGP 2.5.0 or later" in output and not any(line.startswith("e: ") for line in output.splitlines()),
            f"Unexpected Gradle diagnostic in {log}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--kotlin", choices=KOTLIN, required=True)
    parser.add_argument("--portable", action="store_true", help="also build portable JVM and KLIB publications")
    args = parser.parse_args()
    (ROOT / "build").mkdir(exist_ok=True)
    work = Path(tempfile.mkdtemp(prefix=f"release-{args.kotlin}-", dir=ROOT / "build"))
    print(f"Evidence: {work}", flush=True)
    try:
        current, prior = previous(work)
    except (AssertionError, subprocess.CalledProcessError) as error:
        # Keep a diagnostic artifact even when the preflight prevents both publications.
        (work / "migration.log").write_text(f"{error}\n")
        raise
    java = Path(os.environ["JAVA_HOME"]) / "bin/java" if os.environ.get("JAVA_HOME") else "java"
    version = subprocess.check_output([java, "-version"], stderr=subprocess.STDOUT, text=True)
    require('version "17.' in version, "Run the publication comparison with JDK 17")
    native_probe = args.portable and args.kotlin == "2.4.21"
    catalog_wrapper = wrapper(work / "catalog-wrapper", PORTABLE_2421) if native_probe else None
    catalog_version = PORTABLE_2421 if native_probe else CURRENT
    toolchain = {"host": {"os": platform.system(), "arch": platform.machine(), "kernel": platform.release()},
                 "jdk": version.splitlines(), "gradle": (ROOT / "gradle/wrapper/gradle-wrapper.properties").read_text(),
                 "requested_kotlin": args.kotlin, "portable": args.portable}
    if args.portable:
        toolchain.update(catalog_gradle=catalog_version, catalog_checksum=CHECKSUMS[catalog_version])
    evidence = work / "toolchain.json"
    evidence.write_text(json.dumps(toolchain, indent=2) + "\n")
    first = work / "original"
    left, compilers = build(first, args.kotlin, args.portable, catalog_wrapper)
    right, independent = build(work / "independent-checkout", args.kotlin, args.portable, catalog_wrapper)
    compare(left, right, work / "payloads.json")
    require(compilers == independent, "KLIB compiler versions differ between checkouts")
    if args.portable:
        toolchain["klib_compilers"] = compilers
        evidence.write_text(json.dumps(toolchain, indent=2) + "\n")
    if native_probe:
        check_native_diagnostic(first)
    repo = first / "build/repo"
    generated_history(work, repo, args.kotlin)
    count = consumer(work, repo, args.kotlin)
    if args.portable:
        portable_consumer(work, repo, args.kotlin)
    gradle(prior, work / "previous.log", "publishAllPublicationsToFixtureRepository")
    migrate(work, args.kotlin, current, prior / "build/repo", repo)
    check_service_removal(work, repo, args.portable, args.kotlin, (left, compilers))
    print(f"Verified {count} JVM samples and the upgrade from format {current - 1} to {current}")


if __name__ == "__main__":
    main()
