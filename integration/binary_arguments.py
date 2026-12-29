"""Independent Full responses shared by incremental builds and paired mutation trials."""
from argparse import ArgumentParser
from pathlib import Path


ARRAYS = Path(__file__).resolve().parent / "binary-arguments/expected.txt"
MUTABLE = "var:class/read var:class/read var:class/read var:-/-"
CLASS_FIRST = "SSSSSS -/- concrete/concrete get/set/arg get/set/arg " + MUTABLE
MATCH = "matches target interface dispatch"


def interface_first(version):
    # Full changed which parent contributes method and parameter annotations in 2.5.
    return {
        "2.4": "PPPPPP abstract/abstract -/- -/-/- -/-/- " + MUTABLE,
        "2.5": "SSPSSS -/- -/concrete -/set/- -/-/arg val:contract/read val:-/- val:-/read val:contract/-",
    }[version.rpartition(".")[0]]


def expected(mode, last):
    # Full accepts a sibling implementation only if no JVM bridge in Parent owns the call.
    if mode == "NO_COMPATIBILITY":
        receivers = "99, 99, 99, 4, 4, 4, 73, kotlin.Unit, kotlin.Unit, 42, 2, 0, kotlin.Unit, kotlin.Unit"
    elif mode in ("ENABLE", "DISABLE"):
        receivers = "wrong, wrong, wrong, wrong, wrong, wrong, wrong, wrong, wrong, 99, 0, cast, cast, cast"
    else:
        raise ValueError(f"Unknown JVM default mode {mode}")
    return " / ".join([ARRAYS.read_text().rstrip("\n"), receivers, CLASS_FIRST, last])


def comparable(observed, version):
    """Compare exact dispatch with each target. Preserve all common fields and every mismatch."""
    if not version:
        raise ValueError("Missing Kotlin version for inherited dispatch")
    prefix, delimiter, last = observed.rpartition(" / ")
    comparison = MATCH if last == interface_first(version) else "unexpected " + last
    return prefix + delimiter + comparison


if __name__ == "__main__":
    parser = ArgumentParser()
    parser.add_argument("version")
    parser.add_argument("mode")
    args = parser.parse_args()
    print(expected(args.mode, interface_first(args.version)))
