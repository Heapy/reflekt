"""Run from the IDEA project root with Reflekt REPORT enabled on the target compilation."""
from pathlib import Path
from urllib.parse import unquote, urlsplit
from hashlib import sha256
import re
import subprocess
import sys

pattern = re.compile(r"(file://.+?):(\d+):(\d+) Reflekt REPORT: (.+)")
root = Path.cwd()
rows = set()
with subprocess.Popen(["./gradlew", *sys.argv[1:], "--info", "--console=plain", "--rerun-tasks"],
                      stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True) as build:
    for line in build.stdout:
        print(line, end="")
        match = pattern.search(line)
        if not match:
            continue
        uri, number, column, message = match.groups()
        path = Path(unquote(urlsplit(uri).path)).resolve()
        if path.is_file() and path.is_relative_to(root):
            rows.add((path, int(number), int(column), message))
    if build.wait():
        sys.exit(build.returncode)
digests = {path: sha256(path.read_text(encoding="utf-8").encode()).hexdigest() for path in {r[0] for r in rows}}
report = root / "build/reports/reflekt.tsv"
report.parent.mkdir(parents=True, exist_ok=True)
with report.with_suffix(".tmp").open("w", encoding="utf-8") as output:
    for path, number, column, message in sorted(rows):
        print(path.relative_to(root).as_posix(), digests[path], number, column, message, sep="\t", file=output)
output_path = Path(output.name)
output_path.replace(report)
print(f"Reflekt: {len(rows)} diagnostics in {report}")
