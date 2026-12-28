"""One checked R8 distribution for the application smoke test and DEX comparison."""
from pathlib import Path
import subprocess
import sys
import tempfile

from replay import digest

# SDK Build Tools 36 and 37 ship shrinkers that reject Kotlin 2.5 metadata.
VERSION = "9.5.35"
SHA256 = "2736a9475b3b9fb880580c2b81dc9daa837c871d3c01dff395249014adce666a"


def r8_jar(output):
    jar = output / f"r8-{VERSION}.jar"
    output.mkdir(parents=True, exist_ok=True)
    if not jar.is_file():
        with tempfile.TemporaryDirectory(dir=output) as temp:
            path = Path(temp) / jar.name
            url = f"https://storage.googleapis.com/r8-releases/raw/{VERSION}/r8.jar"
            subprocess.run(["curl", "-fsSL", "--retry", "3", url, "-o", path], check=True)
            if digest(path) != SHA256:
                raise ValueError(f"Unexpected R8 checksum for {url}")
            path.replace(jar)
    if digest(jar) != SHA256:
        raise ValueError(f"Unexpected R8 checksum for {jar}")
    return jar


if __name__ == "__main__":
    print(r8_jar(Path(sys.argv[1])))
