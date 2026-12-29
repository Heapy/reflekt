"""Pairwise consumer coverage across published toolchains. Keep absent combinations explicit."""
from dataclasses import asdict, dataclass
from itertools import combinations, product
import json
from pathlib import Path
import re

from gradle_distribution import CHECKSUMS, CURRENT, MINIMUM

KOTLIN = ("2.4.21", "2.5.0")
EAP = "2.5.20-Beta1"
GRADLE = {version: CHECKSUMS[version] for version in (MINIMUM, CURRENT)}
APPLE_IMAGES = ("macos-26", "xcode-27")
RUNNERS = {("linux", "x64"): "ubuntu-24.04", ("linux", "arm64"): "ubuntu-24.04-arm",
           ("macos", "x64"): "macos-26-intel", ("macos", "arm64"): APPLE_IMAGES[0],
           ("windows", "x64"): "windows-2025"}


@dataclass(frozen=True)
class Case:
    kotlin: str
    gradle: str
    jdk: int
    vm: str
    os: str
    arch: str

    def excluded(self):
        if (self.os, self.arch) not in RUNNERS:
            return "No Windows ARM64 archive for these JDK distributions"
        if self.vm == "graalvm" and self.jdk == 25 and self.os == "macos" and self.arch == "x64":
            return "No Intel macOS GraalVM 25 CE archive"
        if self.jdk == 25 and self.gradle == MINIMUM:
            return "Running Gradle on JDK 25 requires Gradle 9.1 or later"
        return None

    def pairs(self):
        return set(combinations(asdict(self).items(), 2))

    @property
    def key(self):
        return f"{self.vm}-{self.jdk}-{self.os}-{self.arch}"


def universe():
    return [Case(*values) for values in product(KOTLIN, GRADLE, (17, 21, 25), ("hotspot", "openj9", "graalvm"),
                                               ("linux", "windows", "macos"), ("x64", "arm64"))]


def select():
    available = {case: case.pairs() for case in universe() if not case.excluded()}
    uncovered = set.union(*available.values())
    chosen = []
    while uncovered:
        row = max(available, key=lambda case: len(available[case] & uncovered))
        chosen.append(row)
        uncovered -= available.pop(row)
    return chosen


def plan(apple_image=None):
    if apple_image is None:
        apple_image = RUNNERS["macos", "arm64"]
    if apple_image not in APPLE_IMAGES:
        raise ValueError(f"Unsupported macOS ARM64 runner: {apple_image}")
    runners = {**RUNNERS, ("macos", "arm64"): apple_image}
    rows = select()
    eap = Case(EAP, CURRENT, 17, "hotspot", "linux", "x64")
    lock = json.loads(Path(__file__).with_name("jdks.json").read_text())
    if set(lock) != {case.key for case in [*rows, eap]}:
        raise ValueError("Update the JDK archives for the selected pairwise rows")

    def info(case):
        release = lock[case.key]
        if not re.fullmatch(r"[a-f0-9]{64}", release["sha256"]):
            raise ValueError(f"Unpinned archive for {case.key}")
        return {**asdict(case), **release, "runner": runners[case.os, case.arch]}

    return {"stable": [info(row) for row in rows], "eap": [info(eap)],
            "not_scheduled": [asdict(c) for c in universe() if not c.excluded() and c not in rows],
            "excluded": [{**asdict(c), "reason": c.excluded()} for c in universe() if c.excluded()]}
