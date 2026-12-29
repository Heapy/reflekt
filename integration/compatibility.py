"""Emit the pairwise matrix or exercise one pinned consumer with its selected JDK."""
import argparse
from hashlib import sha256
import json
import os
from pathlib import Path
import subprocess
import tempfile
import time

from compatibility.consumer import ROOT, exercise, require
from compatibility.matrix import CURRENT, EAP, GRADLE, KOTLIN, plan
from compatibility.preview import PreviewUnavailable, publish


def download(url, target):
    # Three attempts, including process timeouts and backoff, fit in ten minutes of the 25-minute job.
    command = ["curl", "-q", "--fail", "--location", "--proto", "=https", "--proto-redir", "=https",
               "--silent", "--show-error", "--connect-timeout", "15", "--max-time", "180",
               "--speed-limit", "65536", "--speed-time", "30", "--write-out", "%{http_code}",
               "--output", str(target), url]
    for attempt, delay in enumerate((0, 2, 4), 1):
        if delay:
            time.sleep(delay)
        print(f"Downloading {url.rsplit('/', 1)[-1]}, attempt {attempt}/3", flush=True)
        target.unlink(missing_ok=True)
        try:
            result = subprocess.run(command, timeout=190, stdout=subprocess.PIPE, text=True)
        except subprocess.TimeoutExpired:
            reason = "curl process timed out"
        else:
            status = result.stdout.strip()
            if result.returncode == 0 and status == "200":
                return
            reason = f"curl exit {result.returncode}, HTTP {status}"
            # DNS, connect, partial response, timeout, empty reply, receive and HTTP/2 stream errors.
            transient = result.returncode in (5, 6, 7, 18, 28, 52, 56, 92)
            if not transient and not (result.returncode == 22 and status in {"408", "429", "500", "502", "503", "504"}):
                break
        print(f"JDK transfer interrupted ({reason})", flush=True)
    raise RuntimeError(f"JDK download failed for {url} ({reason})")


def archive(case):
    url = case["url"]
    require(url.startswith(("https://github.com/adoptium/temurin", "https://github.com/ibmruntimes/semeru",
                            "https://github.com/graalvm/graalvm-ce-builds/")), url)
    root = Path(os.environ["RUNNER_TEMP"])
    with tempfile.TemporaryDirectory(prefix="jdk-download-", dir=root) as work:
        partial = Path(work) / "download"
        download(url, partial)
        checksum = sha256()
        with partial.open("rb") as stream:
            for chunk in iter(lambda: stream.read(1024 * 1024), b""):
                checksum.update(chunk)
        require(checksum.hexdigest() == case["sha256"], f"Wrong SHA-256 for {url}")
        target = Path(tempfile.mkdtemp(prefix="jdk-", dir=root)) / url.rsplit("/", 1)[-1]
        partial.replace(target)
    with Path(os.environ["GITHUB_OUTPUT"]).open("a") as out:
        print(f"archive={target}", file=out)


def run(kotlin, jdk, gradle, pinned=None, *, advisory_preview=False):
    if kotlin != EAP:
        exercise(kotlin, jdk, gradle, pinned)
        return
    try:
        repo = publish()
    except PreviewUnavailable as error:
        if not advisory_preview:
            raise
        print(f"::warning::Kotlin {EAP} publication failed, preview consumers skipped")
        print(error)
        return
    failures = []
    for version in (*KOTLIN, EAP):
        host = dict(pinned, kotlin=version) if pinned else None
        try:
            exercise(version, jdk, gradle, host, repo)
        except AssertionError as error:
            if version == EAP and advisory_preview:
                print(f"::warning::Kotlin {EAP} consumer failed on the preview publication")
                print(error)
            else:
                failures.append(f"Kotlin {version} consumer failed on the preview publication\n{error}")
    if failures:
        raise AssertionError("\n".join(failures))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest="action", required=True)
    sub.add_parser("plan")
    for action in ("archive", "run"):
        sub.add_parser(action).add_argument("row", type=int)
    local = sub.add_parser("local")
    local.add_argument("--kotlin", choices=(*KOTLIN, EAP), required=True)
    local.add_argument("--gradle", choices=GRADLE, default=CURRENT)
    local.add_argument("--jdk", choices=(17, 21, 25), type=int, required=True)
    args = parser.parse_args()
    if args.action == "local":
        run(args.kotlin, args.jdk, args.gradle)
        return
    matrix = plan(apple_image=os.environ.get("REFLEKT_APPLE_IMAGE"))
    selected = matrix["stable"] + matrix["eap"]
    if args.action == "plan":
        report = ROOT / "build/compatibility/plan.json"
        report.parent.mkdir(parents=True, exist_ok=True)
        report.write_text(json.dumps(matrix, indent=2) + "\n")
        rows = [dict(index=i, eap=row["kotlin"] == EAP, **{k: row[k] for k in ("runner", "jdk", "arch", "kotlin", "vm", "gradle")})
                for i, row in enumerate(selected)]
        print(json.dumps({"include": rows}, separators=(",", ":")))
        return
    require(0 <= args.row < len(selected), f"Invalid matrix row {args.row}")
    row = selected[args.row]
    if args.action == "archive":
        archive(row)
    else:
        run(row["kotlin"], row["jdk"], row["gradle"], row, advisory_preview=True)


if __name__ == "__main__":
    main()
