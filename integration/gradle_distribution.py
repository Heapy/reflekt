"""Pin independent consumer wrappers without changing the project's wrapper."""
import os
from pathlib import Path
import shutil

MINIMUM = "8.14"
PORTABLE_2421 = "8.14.4"
CURRENT = "9.9.4"
# Binary-only SHA-256 values from https://gradle.org/release-checksums/
CHECKSUMS = {
    MINIMUM: "61ad310d3c7d3e5da131b76bbf22b5a4c0786e9d892dae8c1658d4b484de3caa",
    PORTABLE_2421: "f1771298a70f6db5a29daf62378c4e18a17fc33c9ba6b14362e0cdf40610380d",
    CURRENT: "b2e9488498a2495d12f499d55c9a16fc48b1961ef051d384e13276e333de9f9b",
}


def wrapper(folder, version):
    root = Path(__file__).resolve().parents[1]
    folder.mkdir(exist_ok=True)
    for name in ("gradlew", "gradlew.bat"):
        shutil.copy2(root / name, folder)
    shutil.copytree(root / "gradle/wrapper", folder / "gradle/wrapper")
    props = folder / "gradle/wrapper/gradle-wrapper.properties"
    text = props.read_text()
    if f"gradle-{CURRENT}-bin.zip" not in text or CHECKSUMS[CURRENT] not in text:
        raise ValueError("Update the pinned Gradle wrapper version and checksum")
    props.write_text(text.replace(f"gradle-{CURRENT}-bin.zip", f"gradle-{version}-bin.zip")
                     .replace(CHECKSUMS[CURRENT], CHECKSUMS[version]))
    return folder / ("gradlew.bat" if os.name == "nt" else "gradlew")
