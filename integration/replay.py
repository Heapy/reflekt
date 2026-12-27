"""Move a minimized failure between CI and a checkout without depending on build directories."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import platform
import shutil
import subprocess
import sys

ROOT = Path(__file__).resolve().parents[1]
DRIVERS = ("integration/fuzz.py", "integration/stateful.py", "integration/operation_coverage.py")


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


def toolchain():
    wrapper = (ROOT / "gradle/wrapper/gradle-wrapper.properties").read_text().splitlines()
    java = Path(os.environ["JAVA_HOME"]) / "bin/java" if os.environ.get("JAVA_HOME") else "java"
    version = subprocess.check_output([java, "-version"], stderr=subprocess.STDOUT, text=True)
    return {
        "java": next(line for line in version.splitlines() if 'version "' in line),
        "gradle": next(line.split("=", 1)[1] for line in wrapper if line.startswith("distributionUrl=")),
        "python": platform.python_version(),
        "machine": platform.machine(),
        "system": platform.system(),
    }


def driver(command):
    if (len(command) != 4 or command[0] != "python3" or command[1] not in DRIVERS
            or command[2:] != ["--replay", "{manifest}"]):
        raise ValueError(f"Unknown replay command {command}")
    return command[1]


def record(out: Path, *, fixture: Path, seed: int, kotlin: str, passes: list[str], classpath: list[Path],
           edits: list[dict], expected: str, actual: str, command: list[str]) -> Path:
    script = driver(command)
    out.mkdir(parents=True, exist_ok=True)
    if (out / "manifest.json").exists():
        raise FileExistsError(out)
    shutil.copytree(fixture, out / "fixture")
    (out / "expected.txt").write_bytes(expected.encode("utf-8"))
    (out / "actual.txt").write_bytes(actual.encode("utf-8"))
    revision = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=ROOT, text=True).strip()
    data = {
        "schema": 1, "revision": revision, "seed": seed, "kotlin": kotlin, "toolchain": toolchain(),
        "generator": script, "passes": passes, "edits": edits, "command": command,
        "classpath": [{"name": p.name, "sha256": digest(p)} for p in classpath],
        "sha256": {name: digest(out / name) for name in ("fixture", "expected.txt", "actual.txt")},
    }
    manifest = out / "manifest.json"
    manifest.write_text(json.dumps(data, sort_keys=True, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    print(f"Replay with python3 integration/replay.py \"{manifest}\"", file=sys.stderr)
    return manifest


def arguments(path):
    data = json.loads(path.read_text(encoding="utf-8"))
    if data["schema"] != 1 or driver(data["command"]) != data["generator"]:
        raise ValueError("Incompatible replay manifest")
    for name in ("fixture", "expected.txt", "actual.txt"):
        if digest(path.parent / name) != data["sha256"][name]:
            raise ValueError(f"Replay input changed: {name}")
    return [sys.executable, data["generator"], "--replay", str(path.resolve())]


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("manifest", type=Path)
    raise SystemExit(subprocess.call(arguments(parser.parse_args().manifest), cwd=ROOT))
