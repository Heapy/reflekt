"""Compare compiled DevKit options with independently disabled integration and performance controls."""
from pathlib import Path
import shlex
import sys

from optimization_matrix import PASSES


def verify(required, benchmarks, script):
    covered = {name for name, calls in benchmarks.items() if calls}
    invalid = (required - covered) | (set(benchmarks) - required)
    if invalid:
        raise ValueError(f"Missing or unexpected performance controls: {sorted(invalid)}")
    commands = [shlex.split(line, comments=True) for line in script.replace("\\\n", " ").splitlines()
                if line.lstrip().startswith("integration/optimizations.sh ")]
    if len(commands) != 1 or commands[0][:2] != ["integration/optimizations.sh", "$version"]:
        raise ValueError("Expected one integration pass matrix for the requested compiler")
    disabled = commands[0][2:]
    missing = (required | {"all"}) ^ set(disabled)
    if missing or len(set(disabled)) != len(disabled):
        raise ValueError(f"Incorrect disabled integration controls: {sorted(missing)} in {disabled}")


if __name__ == "__main__":
    options = set(Path(sys.argv[1]).read_text().splitlines())
    verify(options, PASSES, Path(__file__).with_name("check.sh").read_text())
    print(f"Verified disabled controls for {len(options)} compiler optimizations")
