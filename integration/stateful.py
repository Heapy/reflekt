"""Check a seeded history against a clean consumer after every edit."""
import argparse
from dataclasses import dataclass
import json
from pathlib import Path
import subprocess
import tempfile

from gradle_preflight import kotlin_toolchain
from replay import Outcome, check_classpath, digest, guarded, publish, read_failure, record, require_fixture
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
    def layout(self):
        return {p.parent.name: digest(p) for p in self.folder.parent.glob("*/sources.json")}

    @property
    def signature(self):
        trigger = self.edits[-1] if self.edits else {"op": "initial"}
        return trigger, self.difference.check, self.difference.witness


def run(work, fixture, kotlin, passes, edits, *, saved=None):
    project = Project(work, fixture, kotlin, passes, any(e.get("mutant") for e in edits))
    (work / "edits.json").write_text(render(edits))
    state = good = outputs = failure = None
    for number, edit in enumerate([{"op": "initial"}, *edits]):
        after = State() if not state else state.change(edit)
        folder = project.build(number, after, state, edit)
        if saved is not None and saved["layout"].get(folder.name) != digest(folder / "sources.json"):
            raise ValueError(f"Generated stateful sources changed at {folder.name}")
        try:
            outputs = verify(folder, after, good, outputs, edit, state, kotlin)
        except Difference as error:
            save_diff(folder, error)
            failure = Failure(edits[:number], error, folder, project.classpath)
            break
        if after.expected():
            good = after
        state = after
        print(f"{work.name} {number}/{len(edits)} {edit['op']} OK", flush=True)
    if saved is not None:
        # The API JAR on this classpath can change during the history.
        check_classpath(saved, project.classpath)
    return failure


def workspace(version, seed):
    work = Path(tempfile.mkdtemp(prefix=f"stateful-{version}-{seed}-", dir=ROOT / "build"))
    print(f"Evidence: {work}", flush=True)
    kotlin_toolchain(work, version)
    return work


def replay_history(path):
    data = read_failure(path, "integration/stateful.py")
    version, seed, passes, edits = (data[key] for key in ("kotlin", "seed", "passes", "edits"))
    if (version not in ("2.4.21", "2.5.0") or type(seed) is not int or not valid(edits)
            or len(data["layout"]) != len(edits) + 1 or passes != [name for name in PASSES if name in passes]):
        raise ValueError("Invalid recorded history or compiler configuration")
    require_fixture(data, FIXTURE)
    if data.get("check") == "build status" and not isinstance(json.loads((path.parent / "actual.txt").read_text()), dict):
        raise ValueError("A status-only recording cannot identify a compiler failure")
    publish(data)
    work = workspace(version, seed)
    failure = run(work / "history", path.resolve().parent / "fixture", version, passes, edits, saved=data)
    if not failure:
        return Outcome.CLEAN
    diff = failure.difference
    print(f"{failure.folder}\n{diff}", flush=True)
    if diff.check == "build status" and not isinstance(json.loads(diff.actual), dict):
        raise ValueError("Missing compiler failure witness")
    if (diff.check != data["check"] or failure.edits != edits
            or diff.expected != (path.parent / "expected.txt").read_text()
            or diff.actual != (path.parent / "actual.txt").read_text()):
        return Outcome.DIFFERENT
    return Outcome.REPRODUCED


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
        outcome = guarded(replay_history, options.replay)
        print(f"Replay: {outcome.name}", flush=True)
        raise SystemExit(outcome)
    if options.prove:
        edits = [{"op": "model", "value": 13}, {"op": "add", "value": "Removed"},
                 {"op": "delete", "value": None, "mutant": True}]
    else:
        if not 20 <= options.edits <= 100:
            parser.error("--edits must be between 20 and 100")
        edits = generate(seed, options.edits)
    if version not in ("2.4.21", "2.5.0") or not isinstance(seed, int) or not valid(edits):
        parser.error("Invalid stateful history")

    work = workspace(version, seed)

    def preserve(out, history, expected, actual, files, check=None, layout=None):
        record(out, fixture=fixture, seed=seed, kotlin=version, passes=passes, classpath=files,
               edits=history, expected=expected, actual=actual, check=check, layout=layout,
               command=["python3", "integration/stateful.py", "--replay", "{manifest}"])

    replay = work / "replay"
    try:
        failure = run(work / "history", fixture, version, passes, edits)
    except (RuntimeError, ValueError, OSError, subprocess.SubprocessError) as error:
        preserve(replay / "original", edits, "Completed history", f"{type(error).__name__}: {error}", [])
        raise
    if not failure:
        if options.prove:
            raise SystemExit("Retained provider escaped detection")
        return
    print(f"{failure.folder}\n{failure.difference}", flush=True)
    original = failure.edits
    preserve(replay / "original", original, failure.difference.expected, failure.difference.actual,
             failure.classpath, failure.difference.check, failure.layout)
    attempts = 0

    def reproduces(candidate, exact=False):
        nonlocal attempts, failure
        attempts += 1
        trial = run(work / f"reduce-{attempts}", fixture, version, passes, candidate)
        if not trial or trial.signature != failure.signature or trial.edits != candidate:
            return False
        if exact and (trial.layout != failure.layout or trial.difference.expected != failure.difference.expected
                      or trial.difference.actual != failure.difference.actual):
            return False
        failure = trial
        return True

    if not reproduces(original, exact=True):
        raise RuntimeError(f"Unstable original history, saved in {replay}")
    reduced = minimize(original, reproduces)
    if reduced != original and not reproduces(reduced, exact=True):
        raise RuntimeError(f"Unstable reduction, original saved in {replay}")
    preserve(replay, reduced, failure.difference.expected, failure.difference.actual,
             failure.classpath, failure.difference.check, failure.layout)
    if options.prove and failure.difference.check == "retained provider" and [e["op"] for e in reduced] == ["add", "delete"]:
        print("Detected retained provider and reduced to add/delete")
        return
    raise SystemExit(1)


if __name__ == "__main__":
    main()
