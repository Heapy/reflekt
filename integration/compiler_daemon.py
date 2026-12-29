"""Cross-check a separate Kotlin daemon against the Gradle report, run file and GC log."""
import re

import compiler_rss


def log_option(folder):
    return f"-Xlog:gc+init=info,gc=info:file={folder}/compiler-%p.log"


def daemon_pid(folder, gradle_pid):
    logs = list(folder.glob("compiler-*.log*"))
    if not logs:
        return None  # The compiler starts inside the first compile task.
    match = re.fullmatch(r"compiler-([1-9][0-9]*)\.log", logs[0].name)
    if len(logs) != 1 or not match or int(match[1]) == gradle_pid:
        raise ValueError(f"Expected a single Kotlin JVM distinct from Gradle {gradle_pid}, got {logs}")
    return int(match[1])


def daemon_peak(folder, gradle_pid, pid, samples, *, system=None, gradle=None, clean=False, legacy=False):
    if (not compiler_rss.positive(pid) or pid != daemon_pid(folder, gradle_pid)
            or not legacy and gradle is None):
        raise ValueError("Missing or inconsistent Kotlin daemon RSS samples")
    return dict(pid=pid, **compiler_rss.peak(samples, pid, system, legacy=legacy, gradle=gradle, clean=clean))


def daemon_identity(report, folder, pid, heap_mib, clean, *, original=None, markers=None):
    marker, = (markers or folder / "instance").glob("kotlin-daemon.*.run")
    destination = log_option(original or folder)
    port, = re.findall(r"^  found daemon on port (\d+) ", report, re.MULTILINE)
    options, = re.findall(r"^  Kotlin compile daemon JVM options: \[(.+)]$", report, re.MULTILINE)
    if (not marker.name.endswith(f".{port}.run") or report.count("  connected to the daemon\n") != 1
            or report.count("  starting the daemon as: ") != int(clean)
            or re.findall(r"-Xmx(\d+)m\b", options) != [str(heap_mib)] or options.count(destination) != 1):
        raise ValueError("Compiler report does not match the isolated daemon, heap or GC log")
    # Kotlin reports the actual VM options separately from the requested options.
    # Only the probe destination and temporary client marker differ between forks.
    options = options.replace(destination, "-Xlog:<probe>")
    options = re.sub(r"-Dkotlin\.daemon\.initiator\.marker\.file=[^,]+", "-D<client>", options)
    log = (folder / f"compiler-{pid}.log").read_text()
    collector, = re.findall(r"\[gc\s*\] Using (.+)$", log, re.MULTILINE)
    settings = dict(collector=collector, options=options)
    for name in ("Version", "CPUs", "Heap Max Capacity"):
        value, = re.findall(rf"\[gc,init\] {name}: (.+)$", log, re.MULTILINE)
        settings[name] = value
    return marker.name, settings
