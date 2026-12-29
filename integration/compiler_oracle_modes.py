"""Cross-check focused JVM controls with optional passes on and off. Never score a STRICT rejection."""
from argparse import ArgumentParser
from pathlib import Path
import re

from compiler_audit import attempt, support
from compiler_campaign import inputs
from compiler_mutation.evidence import save
from compiler_mutation.plan import TOOLS, VERSIONS, file_hash
from compiler_mutation.runner import artifact, execute, normalize
from compiler_profile_diagnostics import SOURCE_CONTRACTS, observations
from compiler_profile_inputs import ADAPTER_PROFILES, PROFILES, units
from mode_diagnostics import compare_modes
from optimization_matrix import PASSES


def options(command, disabled, policy):
    prefix = "plugin:io.heapy.reflekt:"
    args = list(command)
    args[args.index(prefix + "mode=REPORT")] = prefix + "mode=" + policy
    for i, arg in enumerate(args):
        if str(arg).startswith(prefix + "disabledOptimizations="):
            if args[i - 1] != "-P":
                raise ValueError("Malformed optimization option")
            del args[i - 1:i + 1]
            break
    if disabled:
        i = args.index("-classpath")
        args[i:i] = ["-P", prefix + "disabledOptimizations=" + "|".join(PASSES)]
    return args


def compare(report, strict):
    errors = []
    for line in strict.splitlines():
        match = re.fullmatch(r"(.+\.kt:\d+:\d+): error: reflekt STRICT: (.+)", line)
        if match:
            errors.append(f"e: {match[1]} Reflekt STRICT: {match[2]}")
        elif line.strip() and not line.startswith("Picked up JAVA_TOOL_OPTIONS:"):
            raise ValueError(f"Unexpected compiler output: {line}")
    return compare_modes(normalize(report), "\n".join(errors))


def check_strict(path, report, status, expected):
    log = (path / "strict.log").read_text()
    if expected:
        if status != 1:
            raise ValueError(f"Expected a source rejection in {path}")
        return compare(report, log)
    if status != 0 or any(line.strip() and not line.startswith("Picked up JAVA_TOOL_OPTIONS:")
                          for line in log.splitlines()):
        raise ValueError(f"Expected a clean STRICT compilation in {path}")
    # Compare before service registration. The REPORT application's output then checks both binaries.
    classes = path / "strict-classes"
    if not any(classes.rglob("*.class")) or artifact(classes) != artifact(path / "classes"):
        raise ValueError(f"STRICT and REPORT generated different outputs in {path}")
    return 0


def check(cp, root, profile, jar):
    unit, = units(profile)
    base = root / profile
    base.mkdir(parents=True)
    extra = support(root, profile, cp, jar)
    expected = {"application": PROFILES[profile][-1]}
    oracle = attempt(cp, base / "oracle", profile, None, extra, controls=root)
    if oracle["status"] != "ok" or oracle["values"] != expected:
        raise ValueError(f"Invalid reference in {base}")
    expected.update(observations(profile))
    count = len(expected["REPORT.fallback"])

    def run(mode):
        path = base / mode
        warnings = None

        def launch(command, log, timeout):
            nonlocal warnings
            if log.stem != unit:
                return execute(command, log, timeout)
            disabled = mode == "disabled"
            status = execute(options(command, disabled, "REPORT"), log, timeout)
            if status:
                return status
            strict = options(command, disabled, "STRICT")
            strict[strict.index("-d") + 1] = path / "strict-classes"
            warnings = check_strict(path, log.read_text(), execute(strict, path / "strict.log", timeout), count)
            return status

        row = attempt(cp, path, profile, jar, extra, launch=launch, controls=root)
        if (row["status"] != "ok" or row["values"] != expected or row["caller"] != oracle["caller"]
                or any(row["hits"].values()) or warnings != count):
            raise ValueError(f"Invalid unmodified control in {path}")
        return warnings

    return {mode: run(mode) for mode in ("enabled", "disabled")}


def main():
    parser = ArgumentParser(description=__doc__)
    parser.add_argument("--jar", required=True, type=Path)
    parser.add_argument("--inputs", type=Path, default=TOOLS / "build/inputs.json")
    parser.add_argument("--out", required=True, type=Path)
    choices = sorted(n for n in SOURCE_CONTRACTS if len(units(n)) == 1 and n not in ADAPTER_PROFILES)
    parser.add_argument("profile", choices=choices)
    args = parser.parse_args()
    paths, _ = inputs(args.inputs)
    out, jar = args.out.resolve(), args.jar.resolve()
    out.mkdir(parents=True)
    counts = {v: check(paths[v], out / v, args.profile, jar) for v in VERSIONS}
    save(out / "modes.json", dict(purpose="control-only", profile=args.profile, compiler=file_hash(jar), warnings=counts))
    print(counts)


if __name__ == "__main__":
    main()
