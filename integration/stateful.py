"""Check a seeded history against a clean consumer after every edit."""
import argparse
from dataclasses import dataclass
import json
from pathlib import Path
import subprocess
import tempfile

from gradle_preflight import kotlin_toolchain
from replay import arguments, record
from stateful.builds import FIXTURE, PASSES, ROOT, Project
from stateful.edits import State, generate, minimize, valid
from stateful.oracle import Difference, render, save_diff, verify


@dataclass
class Failure:
    edits: list
    difference: Difference
    folder: Path
    classpath: list

    @property
    def signature(self):
        trigger = self.edits[-1] if self.edits else {"op": "initial"}
        return trigger, self.difference.check, self.difference.witness


def run(work, fixture, kotlin, passes, edits):
    project = Project(work, fixture, kotlin, passes, any(e.get("mutant") for e in edits))
    (work / "edits.json").write_text(render(edits))
    state = good = outputs = None
    for number, edit in enumerate([{"op": "initial"}, *edits]):
        after = State() if not state else state.change(edit)
        folder = project.build(number, after, state, edit)
        try:
            outputs = verify(folder, after, good, outputs, edit, state, kotlin)
        except Difference as error:
            save_diff(folder, error)
            return Failure(edits[:number], error, folder, project.classpath)
        if after.expected():
            good = after
        state = after
        print(f"{work.name} {number}/{len(edits)} {edit['op']} OK", flush=True)
    return None


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--kotlin", choices=("2.4.21", "2.5.0"), default="2.5.0")
    parser.add_argument("--seed", type=int, default=2501)
    parser.add_argument("--edits", type=int, default=22)
    parser.add_argument("--disable", action="append", choices=PASSES, default=[])
    special = parser.add_mutually_exclusive_group()
    special.add_argument("--replay", type=Path)
    special.add_argument("--prove", action="store_true", help="retain a deleted provider and verify failure reduction")
    options = parser.parse_args()
    version, seed = options.kotlin, options.seed
    fixture, passes = FIXTURE, [p for p in PASSES if p not in options.disable]
    if options.replay:
        if arguments(options.replay)[1] != "integration/stateful.py":
            parser.error("Expected a stateful manifest")
        data = json.loads(options.replay.read_text())
        version, seed, passes = data["kotlin"], data["seed"], data["passes"]
        fixture = options.replay.resolve().parent / "fixture"
        edits = data["edits"]
        if not set(passes) <= set(PASSES):
            parser.error("The manifest refers to unavailable compiler passes")
    elif options.prove:
        edits = [{"op": "model", "value": 13}, {"op": "add", "value": "Removed"},
                 {"op": "delete", "value": None, "mutant": True}]
    else:
        if not 20 <= options.edits <= 100:
            parser.error("--edits must be between 20 and 100")
        edits = generate(seed, options.edits)
    if version not in ("2.4.21", "2.5.0") or not isinstance(seed, int) or not valid(edits):
        parser.error("Invalid stateful history")

    work = Path(tempfile.mkdtemp(prefix=f"stateful-{version}-{seed}-", dir=ROOT / "build"))
    print(f"Evidence: {work}", flush=True)
    kotlin_toolchain(work, version)
    def preserve(out, history, expected, actual, files):
        record(out, fixture=fixture, seed=seed, kotlin=version, passes=passes, classpath=files,
               edits=history, expected=expected, actual=actual,
               command=["python3", "integration/stateful.py", "--replay", "{manifest}"])

    replay = work / "replay"
    try:
        failure = run(work / "history", fixture, version, passes, edits)
    except (RuntimeError, ValueError, OSError, subprocess.SubprocessError) as error:
        if not options.replay:
            preserve(replay / "original", edits, "Completed history", f"{type(error).__name__}: {error}", [])
        raise
    if not failure:
        if options.prove:
            raise SystemExit("Retained provider escaped detection")
        return
    print(f"{failure.folder}\n{failure.difference}", flush=True)
    if options.replay:
        raise SystemExit(1)

    preserve(replay / "original", failure.edits, failure.difference.expected, failure.difference.actual, failure.classpath)
    attempts = 0

    def reproduces(candidate):
        nonlocal attempts, failure
        attempts += 1
        trial = run(work / f"reduce-{attempts}", fixture, version, passes, candidate)
        if not trial or trial.signature != failure.signature or trial.edits != candidate:
            return False
        failure = trial
        return True

    reduced = minimize(failure.edits, reproduces)
    preserve(replay, reduced, failure.difference.expected, failure.difference.actual, failure.classpath)
    if options.prove and failure.difference.check == "retained provider" and [e["op"] for e in reduced] == ["add", "delete"]:
        print("Detected retained provider and reduced to add/delete")
        return
    raise SystemExit(1)


if __name__ == "__main__":
    main()
