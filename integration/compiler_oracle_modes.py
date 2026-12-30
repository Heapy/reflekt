"""Cross-check focused JVM controls with optional passes on and off. Never score a STRICT rejection."""
from argparse import ArgumentParser
import os
from pathlib import Path
import re

from compiler_audit import attempt, support
from compiler_campaign import inputs
from compiler_mutation.evidence import save
from compiler_mutation.plan import TOOLS, VERSIONS, file_hash
from compiler_mutation.runner import artifact, execute, normalize
from compiler_profile_diagnostics import CHECKED_PROFILES, SOURCE_CONTRACTS, check_report, observations, report_unit
from compiler_profile_inputs import ADAPTER_PROFILES, PROFILES, REPLACEMENTS, module_paths, units
from mode_diagnostics import compare_modes
from optimization_matrix import PASSES


# A complete catalog uses the portable extension alone. There is no JVM optimization pipeline to toggle.
CLEAN_CATALOGS = {"catalog", "portable", "portable-tags", "portable-factories", "portable-views"}


def catalog_report(command):
    prefix = "plugin:io.heapy.reflekt:"
    if (prefix + "portable=true" not in command or prefix + "jvmIndex=false" not in command
            or any(str(arg).startswith(prefix + "mode=") for arg in command)):
        raise ValueError("Expected a portable control without a policy override")
    i = command.index("-classpath")
    return [*command[:i], "-P", prefix + "mode=REPORT", *command[i:]]


def quiet_output(log):
    return all(not line.strip() or line.startswith("Picked up JAVA_TOOL_OPTIONS:") for line in log.splitlines())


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


def strict_command(command, path, disabled, reader, profile=None):
    """Rewire only a real dependency. A replacement library builds independently of its clients."""
    strict = options(command, disabled, "STRICT")
    output = strict.index("-d") + 1
    producer, consumer = module_paths(profile, path / "classes")
    library, client = module_paths(profile, path / "strict-classes")
    if Path(strict[output]) != (consumer if reader else producer):
        raise ValueError(f"Unexpected REPORT destination in {path}")
    strict[output] = client if reader else library
    index = strict.index("-classpath") + 1
    cp = strict[index].split(os.pathsep)
    consumes = reader and profile not in REPLACEMENTS
    if cp.count(str(producer)) != int(consumes) or (consumer != producer and str(consumer) in cp):
        raise ValueError(f"Unexpected producer classpath in {path}")
    if consumes:
        cp[cp.index(str(producer))] = str(library)
        strict[index] = os.pathsep.join(cp)
    return strict


def check_strict(path, report, status, expected, *, logfile="strict.log", module=Path()):
    log = (path / logfile).read_text()
    if expected:
        if status != 1:
            raise ValueError(f"Expected a source rejection in {path}")
        return compare(report, log)
    if status != 0 or not quiet_output(log):
        raise ValueError(f"Expected a clean STRICT compilation in {path}")
    # Compare before service registration. The REPORT application's output then checks both binaries.
    classes = path / "strict-classes" / module
    if not any(classes.rglob("*.class")) or artifact(classes) != artifact(path / "classes" / module):
        raise ValueError(f"STRICT and REPORT generated different outputs in {path}")
    return 0


def check(cp, root, profile, jar):
    sources = units(profile)
    base = root / profile
    base.mkdir(parents=True)
    extra = support(root, profile, cp, jar)
    expected = {"application": PROFILES[profile][-1]}
    oracle = attempt(cp, base / "oracle", profile, None, extra, controls=root)
    if oracle["status"] != "ok" or oracle["values"] != expected:
        raise ValueError(f"Invalid reference in {base}")
    expected.update(observations(profile))
    catalog = profile in CLEAN_CATALOGS
    count = 0 if catalog else len(expected["REPORT.fallback"])
    caller = report_unit(profile)
    if count and caller != sources[-1] and profile not in REPLACEMENTS:
        raise ValueError("A rejected STRICT caller cannot supply a subsequent compilation")
    warnings = [count if unit == caller else 0 for unit in sources]

    def run(mode):
        path = base / mode
        checked = []

        def launch(command, log, timeout):
            if log.stem not in sources:
                return execute(command, log, timeout)
            if log.stem != sources[len(checked)]:
                raise ValueError(f"Unexpected compilation order in {path}")
            disabled = mode == "disabled"
            if catalog:
                command = catalog_report(command)
            status = execute(options(command, disabled, "REPORT"), log, timeout)
            if status:
                return status
            strict = strict_command(command, path, disabled, reader=bool(checked), profile=profile)
            report = log.read_text()
            if catalog:
                if not quiet_output(report):
                    raise ValueError(f"Unexpected portable diagnostic in {log}")
            elif log.stem != caller and any(check_report(normalize(report))):
                raise ValueError(f"Calls outside the caller contract in {log}")
            logfile = "strict.log" if log.stem == caller else f"{log.stem}.strict.log"
            strict_status = execute(strict, path / logfile, timeout)
            # A rejected caller emits no usable classes. Check its independent replacement in isolation.
            module = module_paths(profile, Path())[1] if any(checked) else Path()
            checked.append(check_strict(path, report, strict_status, warnings[len(checked)],
                                        logfile=logfile, module=module))
            return status

        row = attempt(cp, path, profile, jar, extra, launch=launch, controls=root)
        if (row["status"] != "ok" or row["values"] != expected or row["caller"] != oracle["caller"]
                or any(row["hits"].values()) or checked != warnings):
            raise ValueError(f"Invalid unmodified control in {path}")
        return sum(checked)

    modes = ("portable",) if catalog else ("enabled", "disabled")
    return {mode: run(mode) for mode in modes}


def mode_profiles():
    return sorted((SOURCE_CONTRACTS.keys() | CHECKED_PROFILES) - ADAPTER_PROFILES)


def main():
    parser = ArgumentParser(description=__doc__)
    parser.add_argument("--jar", required=True, type=Path)
    parser.add_argument("--inputs", type=Path, default=TOOLS / "build/inputs.json")
    parser.add_argument("--out", required=True, type=Path)
    parser.add_argument("profile", choices=sorted([*mode_profiles(), *CLEAN_CATALOGS]))
    args = parser.parse_args()
    paths, _ = inputs(args.inputs)
    out, jar = args.out.resolve(), args.jar.resolve()
    out.mkdir(parents=True)
    counts = {v: check(paths[v], out / v, args.profile, jar) for v in VERSIONS}
    save(out / "modes.json", dict(purpose="control-only", profile=args.profile, compiler=file_hash(jar), warnings=counts))
    print(counts)


if __name__ == "__main__":
    main()
