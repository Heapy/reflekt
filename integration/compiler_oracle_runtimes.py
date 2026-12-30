"""Exercise fresh unmodified applications on alternate JVMs and packaged classpaths. No mutation credit."""
import os
import subprocess
from zipfile import ZipFile, ZipInfo

from compiler_audit import sample
from compiler_mutation.evidence import save
from compiler_mutation.plan import VERSIONS, file_hash
from compiler_mutation.runner import SampleError, execute
from compiler_profile_inputs import PROFILES, module_paths


def packed_command(command, profile, classes, folder):
    """Replace each output in place. Keep the frozen caller, library order and service descriptors."""
    index = command.index("-cp") + 1
    paths = command[index].split(os.pathsep)
    modules = list(dict.fromkeys(module_paths(profile, classes)))
    if any(paths.count(str(module)) != 1 for module in modules):
        raise ValueError(f"Missing or duplicate runtime output for {profile}")
    for i, module in enumerate(modules):
        if not any(module.rglob("*.class")):
            raise ValueError(f"Empty runtime output in {module}")
        target = folder / f"module-{i}.jar"
        with ZipFile(target, "x") as jar:
            for path in sorted(module.rglob("*")):
                if path.is_file():
                    jar.writestr(ZipInfo(path.relative_to(module).as_posix()), path.read_bytes())
        paths[paths.index(str(module))] = str(target)
    return [*command[:index], os.pathsep.join(paths), *command[index + 1:]]


def observe(command, log, timeout, expected):
    try:
        code = execute(command, log, timeout)
        if code:
            return dict(status="application_error", exit=code)
        value = sample(log.read_text(), expected)
        return dict(status="ok" if value == expected else "different_output")
    except subprocess.TimeoutExpired:
        return dict(status="timed_out")
    except (SampleError, UnicodeError):
        return dict(status="invalid_output")
    except OSError as error:
        return dict(status="launch_error", reason=str(error))


def check_runtimes(out, profile, counts, applications, javas):
    """Replay only the application commands captured by the successful mode checks."""
    modes = set(counts.get(VERSIONS[0], {}))
    if not modes or set(counts) != set(VERSIONS) or any(set(row) != modes for row in counts.values()):
        raise ValueError("Both K2s must check the same modes")
    cases = {(version, role) for version in VERSIONS for role in ("oracle", *modes)}
    if set(applications) != cases or not javas or len(set(javas)) != len(javas):
        raise ValueError("Expected distinct runtime JVMs and all application commands on both K2s")
    rows = []
    for version, role in sorted(cases):
        command, timeout = applications[version, role]
        classes = out / version / profile / role / "classes"
        # A checked profile can have distinct raw values on the two K2s. Preserve each in full.
        original = classes.parent / "application.log"
        expected = sample(original.read_text(), PROFILES[profile][-1])
        baseline = file_hash(original)
        folder = out / "runtime" / version / role
        folder.mkdir(parents=True)
        jar = packed_command(command, profile, classes, folder)
        for i, java in enumerate(javas):
            for layout, launcher in (("directory", command), ("jar", jar)):
                log = folder / f"{i}-{layout}.log"
                result = observe([str(java), *launcher[1:]], log, timeout, expected)
                rows.append(dict(version=version, mode=role, java=str(java), layout=layout, baseline=baseline,
                                 log=log.relative_to(out).as_posix(), sha256=file_hash(log) if log.is_file() else None,
                                 **result))
    failures = sum(row["status"] != "ok" for row in rows)
    save(out / "runtimes.json", dict(purpose="control-only", profile=profile, failures=failures, runs=rows))
    if failures:
        raise ValueError(f"{failures} runtime checks failed. See {out / 'runtimes.json'}")
    return len(rows)
