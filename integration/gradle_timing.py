"""Measure the Gradle client process and the dependent tasks on the route to scale.jar."""
from pathlib import Path
import shutil

from benchmark_forks import elapsed

SCRIPT = ".reflekt-scale.init.gradle"


def install(project):
    shutil.copyfile(Path(__file__).with_name("scale_tasks.gradle"), project / SCRIPT)


def attach(command, project):
    script = project / SCRIPT
    if not script.is_file():
        return None
    output = project / "scale-tasks.tsv"
    output.unlink(missing_ok=True)
    command.extend(["--init-script", script])
    return output


def read(output):
    header, *lines = output.read_text(encoding="utf-8").splitlines()
    daemon, engine = header.split("\t")
    tasks = {}
    for entry in lines:
        name, start, end, outcome = entry.split("\t")
        if name in tasks:
            raise ValueError(f"Duplicate Gradle finish event for {name}")
        tasks[name] = [int(start), int(end), outcome]
    return dict(daemon=int(daemon), engine=engine, tasks=tasks)


def duration(sample, name):
    start, end, _ = sample["gradle"]["tasks"][":scale:" + name]
    return end - start


def outside(sample):
    return sample["wallMs"] - duration(sample, "compileKotlin")


def validate(sample, engine, clean, previous=0):
    kotlin, wall = elapsed(sample, "kotlinMs")
    trace = sample.get("gradle")
    if (not isinstance(trace, dict) or type(trace.get("daemon")) is not int or trace["daemon"] <= 0
            or type(sample.get("daemon")) is not int or trace["daemon"] != sample["daemon"]
            or trace.get("engine") != engine):
        raise ValueError(f"Missing or mismatched Gradle trace for {engine}")
    order = [":scale:clean"] if clean else []
    order.append(":scale:compileKotlin")
    if engine.startswith("reflekt"):
        order.append(":scale:indexReflekt")
    order.extend([":scale:jar", ":scale:scaleClasspath"])
    tasks = trace.get("tasks")
    if not isinstance(tasks, dict) or set(tasks) != set(order):
        raise ValueError(f"Expected {engine} Gradle tasks {order}")
    for name in order:
        row = tasks[name]
        if (not isinstance(row, list) or len(row) != 3 or type(row[0]) is not int or type(row[1]) is not int
                or not 0 < row[0] <= row[1] or row[0] < previous):
            raise ValueError(f"Invalid or overlapping Gradle times for {name}")
        can_skip = name == ":scale:clean" or (name == ":scale:indexReflekt" and not clean)
        if row[2] != "executed" and not (can_skip and row[2] == "up-to-date"):
            raise ValueError(f"Unexpected Gradle outcome for {name}: {row[2]}")
        previous = row[1]
    # Both listeners observe the same millisecond event. KGP writes seconds to its report.
    measured = duration(sample, "compileKotlin")
    if kotlin not in (measured, measured / 1000 * 1000):
        raise ValueError("Gradle compileKotlin duration differs from the Kotlin report")
    if previous - tasks[order[0]][0] > wall:
        raise ValueError("Gradle task execution does not fit the measured build wall time")
    return previous


def check_daemons(pids, key, pid):
    if pids.setdefault(key, pid) != pid:
        raise ValueError(f"Gradle daemon restart during {key} measurements")
    if len(set(pids.values())) != len(pids):
        raise ValueError("Gradle daemon shared between independent measurements")


def check_selection(output, pid):
    log = output / f"codecache-{pid}.txt"
    if not log.is_file():
        raise ValueError(f"Missing Gradle daemon selection log for PID {pid}")
    if log.stat().st_size:
        raise ValueError(f"Gradle daemon CodeCache warning in {log}")


def configure_daemon(project, output, heap_mib=None):
    install(project)
    heap = "2g" if heap_mib is None else f"{heap_mib}m"
    # An absolute log destination is also a distinct, verifiable daemon selection argument.
    with (project / "gradle.properties").open("a") as out:
        out.write('\norg.gradle.daemon.idletimeout=120000\norg.gradle.configuration-cache=false\n'
                  f'org.gradle.jvmargs=-Xmx{heap} -Dfile.encoding=UTF-8 -XX:ReservedCodeCacheSize=512m '
                  f'"-Xlog:codecache=warning:file={output}/codecache-%p.txt"\n')
    with (project / "settings.gradle.kts").open("a") as out:
        out.write('\nfile("gradle.pid").writeText(ProcessHandle.current().pid().toString())\n')


def record_daemon(project, pids, key, sample):
    marker = project / "gradle.pid"
    pid = int(marker.read_text())
    marker.unlink()  # A skipped settings script must not reuse the previous sample's PID.
    check_daemons(pids, key, pid)
    sample["daemon"] = pid
