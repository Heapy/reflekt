"""Emit the pairwise matrix or exercise one pinned consumer with its selected JDK."""
import argparse
from hashlib import sha256
import json
import os
from pathlib import Path
import subprocess
import tempfile

from compatibility.consumer import ROOT, exercise, require
from compatibility.matrix import CURRENT, EAP, GRADLE, KOTLIN, plan
from compatibility.preview import publish


def archive(case):
    url = case["url"]
    require(url.startswith(("https://github.com/adoptium/temurin", "https://github.com/ibmruntimes/semeru",
                            "https://github.com/graalvm/graalvm-ce-builds/")), url)
    target = Path(tempfile.mkdtemp(prefix="jdk-", dir=os.environ["RUNNER_TEMP"])) / url.split("/")[-1]
    subprocess.run(["curl", "--fail", "--location", "--proto", "=https", "--retry", "3", "--output", str(target), url],
                   check=True)
    checksum = sha256()
    with target.open("rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            checksum.update(chunk)
    require(checksum.hexdigest() == case["sha256"], f"Wrong SHA-256 for {url}")
    with Path(os.environ["GITHUB_OUTPUT"]).open("a") as out:
        print(f"archive={target}", file=out)


def run(kotlin, jdk, gradle, pinned=None):
    if kotlin != EAP:
        exercise(kotlin, jdk, gradle, pinned)
        return
    repo = publish()
    for version in (EAP, *KOTLIN):
        host = dict(pinned, kotlin=version) if pinned else None
        exercise(version, jdk, gradle, host, repo)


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
    matrix = plan()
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
        run(row["kotlin"], row["jdk"], row["gradle"], row)


if __name__ == "__main__":
    main()
