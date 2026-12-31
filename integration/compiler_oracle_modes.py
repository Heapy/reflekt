"""Cross-check focused JVM controls with optional passes on and off. Never score a STRICT rejection."""
from argparse import ArgumentParser
import os
from pathlib import Path
import re

import compiler_profile_history as history
from compiler_audit import attempt, load_adapters, register_providers, sample, support
from compiler_campaign import inputs
from compiler_oracle_runtimes import check_runtimes
from compiler_mutation.evidence import save
from compiler_mutation.plan import TOOLS, VERSIONS, file_hash
from compiler_mutation.runner import MARKER, artifact, execute, normalize
from compiler_profile_diagnostics import (
    CHECKED_PROFILES, INDEXED_REASON, SOURCE_CONTRACTS, check_report, emitted, observations, portable_lines, report_unit,
)
from compiler_profile_inputs import ADAPTER_PROFILES, PORTABLE_PROFILES, PORTABLE_READERS, PROFILES, REPLACEMENTS, module_paths, units
from mode_diagnostics import compare_modes
from optimization_matrix import PASSES


# A complete catalog uses the portable extension alone. There is no JVM optimization pipeline to toggle.
CLEAN_CATALOGS = {"catalog", "portable", "portable-tags", "portable-factories", "portable-views", "portable-choice"}
CLEAN_HISTORIES = {history.RETENTION, history.HEADER}


def catalog_report(command):
    prefix = "plugin:io.heapy.reflekt:"
    if (prefix + "portable=true" not in command or prefix + "jvmIndex=false" not in command
            or any(str(arg).startswith(prefix + "mode=") for arg in command)):
        raise ValueError("Expected a portable control without a policy override")
    i = command.index("-classpath")
    return [*command[:i], "-P", prefix + "mode=REPORT", *command[i:]]


def portable_strict(profile, version, report, strict, status):
    """STRICT rejects the missing source marker and every public name lookup at the same sites."""
    if (profile not in PORTABLE_READERS or status != 1 or MARKER.search(report) or MARKER.search(strict)
            or observations(profile, report, version=version) != observations(profile)):
        raise ValueError("Invalid portable reader control")
    expected = []
    for line in portable_lines(report, version):
        site, warning, _ = line.partition(": warning: reflekt REPORT: ")
        if warning:
            expected.append(f"{site}: error: reflekt STRICT: catalogOf cannot resolve "
                            "publish.CompileOnlyMarker on domain.CompanionEntry as an annotation")
        else:
            expected.append(line.replace(": info: reflekt REPORT: ", ": error: reflekt STRICT: ", 1))
    if portable_lines(strict, version) != expected:
        raise ValueError("Inconsistent portable STRICT rejection")
    return len(expected)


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


HISTORY_DIAGNOSTIC = re.compile(
    r"^(?:.*\.kt:\d+:\d+: )?(?:error|warning):|reflekt (?:decision|REPORT:|STRICT:|compilation report:)", re.I | re.M)


def history_result(path, profile, version, expected, policy):
    """Only compare complete application snapshots after checking the actual edit sequence."""
    logs = {p.stem: p.read_text() for p in path.glob("*.log")}
    value = sample(logs.pop("application"), expected["application"])
    phases = history.validate(logs, value, sample, True, profile)
    if value != expected["application"] or any(MARKER.search(log) for log in phases.values()):
        raise ValueError(f"Invalid history result in {path}")
    if policy == "REPORT":
        if {"application": value, **emitted(profile, phases, version)} != expected:
            raise ValueError(f"Unexpected REPORT history in {path}")
    elif policy != "STRICT" or any(HISTORY_DIAGNOSTIC.search(log) for log in phases.values()):
        raise ValueError(f"Unexpected STRICT diagnostics in {path}")
    classes = path / "classes"
    if not all(any((classes / phase).rglob("*.class")) for phase in history.PHASES):
        raise ValueError(f"Incomplete history snapshots in {path}")
    return artifact(classes)


def history_modes(cp, root, profile, jar, base, expected):
    """Run each policy with an independent IC cache. Only histories with no warnings can finish STRICT."""
    if profile not in CLEAN_HISTORIES or expected["REPORT.fallback"]:
        raise ValueError("A rejected STRICT edit cannot validate a subsequent refresh")

    def run(mode, policy):
        path = base / mode / policy
        path.mkdir(parents=True)

        def launch(command, log, timeout):
            if log.stem in history.PHASES:
                command = options(command, mode == "disabled", policy)
            return execute(command, log, timeout)

        error = history.run(cp, path, jar, launch, root, register_providers, profile)
        if error:
            raise ValueError(f"History failed in {path}: {error}")
        return history_result(path, profile, root.name, expected, policy)

    for mode in ("enabled", "disabled"):
        if run(mode, "REPORT") != run(mode, "STRICT"):
            raise ValueError(f"STRICT and REPORT generated different history outputs in {base / mode}")
    return {"enabled": 0, "disabled": 0}


def mode_contract(profile, mode):
    expected = {"application": PROFILES[profile][-1], **observations(profile)}
    if profile == "shelf-views" and mode == "disabled":
        # A direct read of ordinary properties bypasses the private extension. Indexed lookup checks the whole group.
        warning = f"32:27 declaredMemberProperties ({INDEXED_REASON})"
        expected["REPORT.fallback"] = sorted([*expected["REPORT.fallback"], warning])
    return expected


def check(cp, root, profile, jar, *, applications=None):
    sources = units(profile)
    base = root / profile
    base.mkdir(parents=True)
    extra = support(root, profile, cp, jar)

    def observe(command, log, timeout):
        if applications is not None and log.name == "application.log":
            key = root.name, log.parent.name
            if key in applications:
                raise ValueError(f"Duplicate application for {key}")
            applications[key] = (command, timeout)
        return execute(command, log, timeout)

    oracle = attempt(cp, base / "oracle", profile, None, extra, controls=root, launch=observe)
    if oracle["status"] != "ok" or oracle["values"] != {"application": PROFILES[profile][-1]}:
        raise ValueError(f"Invalid reference in {base}")
    if profile in CLEAN_HISTORIES:
        return history_modes(cp, root, profile, jar, base, mode_contract(profile, "enabled"))
    portable = profile in PORTABLE_PROFILES
    caller = report_unit(profile)

    def run(mode):
        expected = mode_contract(profile, mode)
        if profile in PORTABLE_READERS:
            count = 2 + len(expected["REPORT.portable"])
        else:
            count = 0 if portable else len(expected["REPORT.fallback"])
        if count and caller != sources[-1] and profile not in REPLACEMENTS:
            raise ValueError("A rejected STRICT caller cannot supply a subsequent compilation")
        warnings = [count if unit == caller else 0 for unit in sources]
        path = base / mode
        checked = []

        def launch(command, log, timeout):
            if log.stem not in sources:
                return observe(command, log, timeout)
            if log.stem != sources[len(checked)]:
                raise ValueError(f"Unexpected compilation order in {path}")
            disabled = mode == "disabled"
            if profile in CLEAN_CATALOGS:
                command = catalog_report(command)
            status = execute(options(command, disabled, "REPORT"), log, timeout)
            if status:
                return status
            strict = strict_command(command, path, disabled, reader=bool(checked), profile=profile)
            report = log.read_text()
            if portable:
                if (profile in CLEAN_CATALOGS or log.stem != caller) and not quiet_output(report):
                    raise ValueError(f"Unexpected portable diagnostic in {log}")
            elif log.stem != caller and any(check_report(normalize(report))):
                raise ValueError(f"Calls outside the caller contract in {log}")
            logfile = "strict.log" if log.stem == caller else f"{log.stem}.strict.log"
            strict_status = execute(strict, path / logfile, timeout)
            if profile in PORTABLE_READERS and log.stem == caller:
                checked.append(portable_strict(profile, root.name, report, (path / logfile).read_text(), strict_status))
                return status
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

    modes = ("portable",) if portable else ("enabled", "disabled")
    return {mode: run(mode) for mode in modes}


def mode_profiles(*, adapters=False):
    # The outer-local contract checks each call against INNER_SITES in risks().
    checked = SOURCE_CONTRACTS.keys() | CHECKED_PROFILES | CLEAN_HISTORIES | {"outer-local"}
    return sorted(checked if adapters else checked - ADAPTER_PROFILES)


def main():
    parser = ArgumentParser(description=__doc__)
    parser.add_argument("--jar", required=True, type=Path)
    parser.add_argument("--inputs", type=Path, default=TOOLS / "build/inputs.json")
    parser.add_argument("--adapters", type=Path, default=TOOLS / "build/adapters.json",
                        help="Classpath manifest from mutationAdapters, required only for Lite profiles")
    parser.add_argument("--out", required=True, type=Path)
    parser.add_argument("--runtime-java", action="append", type=Path, default=[], metavar="JAVA",
                        help="Also run the JVM applications from directories and JARs with this java executable. "
                             "Repeat for more JDKs. Excludes incremental histories.")
    parser.add_argument("profile", choices=sorted([*mode_profiles(adapters=True), *PORTABLE_PROFILES]))
    args = parser.parse_args()
    javas = [java.resolve() for java in args.runtime_java]
    if javas and args.profile in history.NAMES:
        parser.error("--runtime-java requires a JVM profile without incremental edits")
    if len(set(javas)) != len(javas) or any(not java.is_file() or not os.access(java, os.X_OK) for java in javas):
        parser.error("--runtime-java expects distinct java executables")
    paths, _ = inputs(args.inputs)
    if args.profile in ADAPTER_PROFILES:
        load_adapters(paths, args.adapters)
    out, jar = args.out.resolve(), args.jar.resolve()
    out.mkdir(parents=True)
    applications = {} if javas else None
    counts = {v: check(paths[v], out / v, args.profile, jar, applications=applications) for v in VERSIONS}
    save(out / "modes.json", dict(purpose="control-only", profile=args.profile, compiler=file_hash(jar), warnings=counts))
    print(counts)
    if javas:
        print("Runtime checks", check_runtimes(out, args.profile, counts, applications, javas))


if __name__ == "__main__":
    main()
