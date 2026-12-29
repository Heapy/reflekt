"""Move a minimized failure between CI and a checkout without depending on build directories."""
import argparse
from enum import IntEnum
import hashlib
import json
import os
from pathlib import Path
import platform
import re
from runpy import run_path
import shutil
import subprocess
import sys

ROOT = Path(__file__).resolve().parents[1]
DRIVERS = {
    "integration/fuzz.py": "replay",
    "integration/signature_testing.py": "replay_signatures",
    "integration/stateful.py": "replay_history",
    "integration/operation_coverage.py": "replay_coverage",
}


def digest(path):
    result = hashlib.sha256()
    if path.is_file():
        with path.open("rb") as stream:
            for chunk in iter(lambda: stream.read(1024 * 1024), b""):
                result.update(chunk)
    elif path.is_dir():
        for entry in sorted(p for p in path.rglob("*") if p.is_file()):
            result.update(entry.relative_to(path).as_posix().encode("utf-8") + b"\0")
            result.update(bytes.fromhex(digest(entry)))
    else:
        raise FileNotFoundError(path)
    return result.hexdigest()


def gradle_distribution():
    lines = (ROOT / "gradle/wrapper/gradle-wrapper.properties").read_text().splitlines()
    return next(line.split("=", 1)[1] for line in lines if line.startswith("distributionUrl="))


def toolchain():
    java = Path(os.environ["JAVA_HOME"]) / "bin/java" if os.environ.get("JAVA_HOME") else "java"
    version = subprocess.check_output([java, "-version"], stderr=subprocess.STDOUT, text=True)
    return {
        "java": next(line for line in version.splitlines() if 'version "' in line),
        "gradle": gradle_distribution(),
        "python": platform.python_version(),
        "machine": platform.machine(),
        "system": platform.system(),
    }


def driver(command):
    if (len(command) != 4 or command[0] != "python3" or command[1] not in DRIVERS
            or command[2:] != ["--replay", "{manifest}"]):
        raise ValueError(f"Unknown replay command {command}")
    return command[1]


class Outcome(IntEnum):
    CLEAN = 0
    REPRODUCED = 1
    DIFFERENT = 2
    ERROR = 3


def guarded(action, *args):
    try:
        return action(*args)
    except Exception as error:
        print(f"Replay failed: {error}", file=sys.stderr)
        return Outcome.ERROR


def revision():
    return subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=ROOT, text=True).strip()


def artifacts(files):
    return [{"name": p.name, "sha256": digest(p)} for p in files]


def publish(data, *tasks):
    for key, current in (("revision", revision()), ("toolchain", toolchain())):
        if data[key] != current:
            if key == "toolchain" and data["generator"] != "integration/fuzz.py":
                for name in ("gradle", "java", "python"):
                    if data[key].get(name) != current[name]:
                        raise ValueError(f"Replay requires recorded {name} {data[key].get(name)}, found {current[name]}")
            print(f"Replay warning: {key} changed from {data[key]} to {current}", file=sys.stderr)
    subprocess.run(["./gradlew", "publishAllPublicationsToFixtureRepository", *tasks], cwd=ROOT, check=True)


def require_compilation(log, tasks):
    completed = set(re.findall(r"^> Task (\S+:compileKotlin)$", log, re.M))
    if (not set(tasks) <= completed or not re.search(r"^BUILD SUCCESSFUL in ", log, re.M)
            or re.search(r"^(?:e: |> Task \S+ FAILED$)", log, re.M)):
        raise RuntimeError(f"No successful compilation of {sorted(tasks)}")


def compilation_failures(log, status, rejected):
    # A compiler rejection needs both Gradle's failed task and a source diagnostic
    # for the same module. Transport, daemon and mixed failures are inconclusive.
    failed = re.findall(r"^> Task (\S+) FAILED$", log, re.M)
    causes = re.findall(r"^\* What went wrong:\nExecution failed for task '([^']+)'[^\n]*\n"
                        r"> A failure occurred while executing [^\n]+\n"
                        r"   > (Kotlin compiler(?: error|: [A-Z_0-9]+))$", log, re.M)
    if (status != int(bool(failed)) or set(failed) != rejected or len(failed) != len(rejected)
            or len(causes) != len(failed) or set(dict(causes)) != rejected
            or log.count("* What went wrong:") != len(causes)):
        raise RuntimeError(f"Exit {status} is not explained by Kotlin compilation of {sorted(rejected)}")
    return dict(causes)


def require_fixture(data, fixture):
    if digest(fixture) != data["sha256"]["fixture"]:
        raise ValueError(f"Current {data['generator']} fixture differs from the recorded sources")


def scenario(data):
    fields = ("generator", "seed", "kotlin", "passes", "edits", "check", "layout")
    encoded = json.dumps({k: data.get(k) for k in fields}, sort_keys=True).encode()
    return hashlib.sha256(encoded).hexdigest()


def check_classpath(data, files):
    recorded, actual = data["classpath"], artifacts(files)
    if recorded != actual:
        def entries(items):
            return {(item["name"], item["sha256"]) for item in items}

        changed = sorted({name for name, _ in entries(recorded) ^ entries(actual)})
        detail = ", ".join(changed) if changed else "order or multiplicity"
        print(f"Replay warning: classpath SHA-256 comparison changed ({detail})", file=sys.stderr)


def record(out: Path, *, fixture: Path, seed: int, kotlin: str, passes: list[str], classpath: list[Path],
           edits: list[dict], expected: str, actual: str, command: list[str], check: str | None = None,
           layout: dict | None = None) -> Path:
    script = driver(command)
    out.mkdir(parents=True, exist_ok=True)
    if (out / "manifest.json").exists():
        raise FileExistsError(out)
    shutil.copytree(fixture, out / "fixture")
    (out / "expected.txt").write_bytes(expected.encode("utf-8"))
    (out / "actual.txt").write_bytes(actual.encode("utf-8"))
    data = {
        "schema": 1, "revision": revision(), "seed": seed, "kotlin": kotlin, "toolchain": toolchain(),
        "generator": script, "passes": passes, "edits": edits, "command": command,
        "classpath": artifacts(classpath),
        "sha256": {name: digest(out / name) for name in ("fixture", "expected.txt", "actual.txt")},
    }
    if check is not None:
        data["check"] = check
    if layout is not None:
        data["layout"] = layout
    if script != "integration/fuzz.py":
        data["sha256"]["scenario"] = scenario(data)
    manifest = out / "manifest.json"
    manifest.write_text(json.dumps(data, sort_keys=True, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    print(f"Replay with python3 integration/replay.py \"{manifest}\"", file=sys.stderr)
    return manifest


def read_manifest(path, script=None):
    data = json.loads(path.read_text(encoding="utf-8"))
    if data["schema"] != 1 or driver(data["command"]) != data["generator"]:
        raise ValueError("Incompatible replay manifest")
    for name in ("fixture", "expected.txt", "actual.txt"):
        if digest(path.parent / name) != data["sha256"][name]:
            raise ValueError(f"Replay input changed: {name}")
    if "scenario" in data["sha256"] and scenario(data) != data["sha256"]["scenario"]:
        raise ValueError("Replay history, configuration or failure witness changed")
    if script is not None and script != data["generator"]:
        raise ValueError(f"Expected a {script} manifest")
    return data


def read_failure(path, script):
    data = read_manifest(path, script)
    if not data.get("check") or "scenario" not in data["sha256"] or not data.get("layout"):
        raise ValueError(f"{script} needs a recorded failure identity and source history")
    return data


def arguments(path):
    data = read_manifest(path)
    return [sys.executable, data["generator"], "--replay", str(path.resolve())]


def dispatch(path):
    # A Python process can exit 1 on an import error. Only a driver's explicit outcome
    # can certify a reproduced failure.
    script = arguments(path)[1]
    try:
        result = run_path(str(ROOT / script))[DRIVERS[script]](path.resolve())
    except SystemExit as error:
        raise RuntimeError(f"Replay driver {script} exited without a result") from error
    if not isinstance(result, IntEnum) or result.name != Outcome(result).name:
        raise ValueError(f"Missing replay outcome from {script}")
    return Outcome(result)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("manifest", type=Path)
    path = parser.parse_args().manifest
    outcome = guarded(dispatch, path)
    print(f"Replay: {outcome.name}", flush=True)
    raise SystemExit(outcome)
