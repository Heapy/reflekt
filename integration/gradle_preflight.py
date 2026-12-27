"""Warm Gradle dependencies without rerunning a consumer, test, or measured task."""
import argparse
import os
from pathlib import Path
import re
import subprocess
import time


def throttled_classpath(problem):
    # The Plugin Portal redirects buildscript dependencies to Maven Central.
    return re.fullmatch(
        r"A problem occurred configuring (?:root )?project '[^'\n]+'\.\n"
        r"> Could not resolve all artifacts for configuration 'classpath'\.\n"
        r"   > Could not download [^\n]+\n"
        r"      > Could not get resource 'https://(?:plugins\.gradle\.org/m2|repo\.maven\.apache\.org/maven2)/([\w./+-]+)'\.\n"
        r"         > Could not (?:GET|HEAD) 'https://repo\.maven\.apache\.org/maven2/\1'\.\n"
        r"            > Received status code 429 from server: Too Many Requests",
        problem,
    ) is not None


def wrapper(project):
    return project / ("gradlew.bat" if os.name == "nt" else "gradlew")


def help_only(gradle, project, retryable, *, waits):
    command = [*gradle, "-p", str(project), "--console=plain", "--no-configuration-cache", "--no-configure-on-demand"]
    for delay in (*waits, None):
        result = subprocess.run([*command, "help"], cwd=project, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
        if result.returncode == 0:
            return
        output = result.stdout
        print(output, end="", flush=True)
        problem = re.findall(r"^\* What went wrong:\n(.*?)\n\n\* Try:", output, re.M | re.S)
        if (delay is None or len(problem) != 1 or output.count("FAILURE: Build failed with an exception.") != 1
                or re.search(r"^(> Task |e: |Execution failed for task )", output, re.M)
                or not retryable(problem[0])):
            result.check_returncode()
        print(f"Retrying Gradle dependency resolution in {delay}s.", flush=True)
        time.sleep(delay)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("checkout", type=Path)
    folder = parser.parse_args().checkout.resolve()
    help_only([wrapper(folder)], folder, throttled_classpath, waits=(30, 90))
