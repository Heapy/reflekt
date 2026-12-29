"""Require one observation for every JVM slot, binding mode and argument kind."""
from collections import Counter
from itertools import product
from pathlib import Path
import sys


def check(prefix, lines):
    slots = ("box nested optional required lift rebound method exact specialized boxed wide boxwide inherited "
             "narrow narrow-required narrow-wide")
    expected = Counter(product(slots.split(), ("true", "false"), ("null", "Short", "Integer", "Long")))
    actual = Counter(tuple(line.split()[2:5]) for line in lines if line.startswith(f"{prefix} number-bound "))
    if actual != expected:
        raise SystemExit(f"Missing {expected - actual} unexpected {actual - expected}")


if __name__ == "__main__":
    check(sys.argv[1], Path(sys.argv[2]).read_text().splitlines())
