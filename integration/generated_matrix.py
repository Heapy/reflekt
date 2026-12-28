"""Reconcile all shards of a nightly seed and replay the incremental evidence offline."""
import argparse
from functools import cache
import json
from pathlib import Path
import re
import shutil
import tempfile

from fuzz.build import KOTLIN
from fuzz.observations import operations
from fuzz.programs import FIXED, Fixture, render
from generate import seeded
from optimization_matrix import PASSES, variants
from replay import read_manifest
from stateful.edits import State, generate
from stateful.oracle import Difference, equal, verify

SHARDS = range(4)
PER_SHARD = 512
EDITS = 100


def artifact_names(label):
    return {f"seed-{label}-{v}-{s}" for v in KOTLIN for s in (*SHARDS, "history")}


def check_inventory(folder, label):
    expected = artifact_names(label)
    found = {p.name for p in folder.iterdir() if p.is_dir()}
    if expected != found:
        raise ValueError(f"missing {sorted(expected - found)}, unexpected {sorted(found - expected)}")


@cache
def observations(seed, shard):
    start = shard * PER_SHARD
    case = Fixture(tuple(seeded(seed, i) for i in range(start, start + PER_SHARD)),
                   tuple(FIXED) if shard == 0 else ())
    with tempfile.TemporaryDirectory() as work:
        render(case, Path(work))
        return sum(len(operations(source)) for source in Path(work).glob("*.kt"))


def check_fuzz(folder, version, seed, shard, revision):
    # Reconstruct the interval independently of the sharding algorithm used by the producer.
    start = PER_SHARD * shard
    spans = [[i, i + 32] for i in range(start, start + PER_SHARD, 32)]
    expected = dict(revision=revision, kotlin=version, seed=seed, modes=list(variants()), count=PER_SHARD,
                    batches=spans)
    if json.loads((folder / "batches.json").read_text()) != expected:
        raise ValueError(f"Unexpected plan for {version} shard {shard}")
    total = observations(seed, shard) * len(expected["modes"])
    lines = [f"Revision {revision}"]
    lines.extend(f"Kotlin {version}, seed {seed}, programs {a}..{b - 1}" for a, b in spans)
    lines.append(f"Matched {total} observations from {PER_SHARD} programs in {len(expected['modes'])} modes")
    if (folder / "seed.log").read_text().splitlines() != lines:
        raise ValueError(f"Incomplete results for {version} shard {shard}")
    return total


def history_paths(folder, version, seed, lines):
    paths = [Path(row.removeprefix("Evidence: ")) for row in lines if row.startswith("Evidence: ")]
    names = {p.name for p in folder.iterdir() if p.is_dir()}
    if (len(paths) != 2 or len(names) != 2 or {p.name for p in paths} != names or
            any(not p.is_absolute() or not p.name.startswith(f"stateful-{version}-{seed}-") for p in paths) or
            (folder / paths[0].name / "replay").exists() or not (folder / paths[1].name / "replay").is_dir()):
        raise ValueError(f"Wrong history or reducer for Kotlin {version}, seed {seed}")
    return tuple(paths)


def replay_steps(folder, original, version, edits, *, proof=False):
    history = folder / original.name / "history"
    equal("recorded edits", edits, json.loads((history / "edits.json").read_text()))
    steps = [{"op": "initial"}, *edits]
    names = [f"{i:03}-{edit['op']}" for i, edit in enumerate(steps)]
    equal("history steps", names, sorted(p.name for p in history.iterdir() if p.is_dir()))
    state = good = outputs = failure = None
    errors = 0
    for name, edit in zip(names, steps):
        after = state.change(edit) if state else State()
        source = history / name
        # The oracle regenerates JSON and attributes diagnostics using absolute file URIs.
        # Keep the downloaded originals intact for independent comparisons.
        inventories = ("invalidation.json", "ic.json", "fresh.json")
        with tempfile.TemporaryDirectory() as temp:
            scratch = shutil.copytree(source, Path(temp) / name, ignore=shutil.ignore_patterns(*inventories))
            log = scratch / "build.log"
            prefix = (original / "history/project").as_uri() + "/"
            log.write_text(log.read_text().replace(prefix, (scratch.parent / "project").as_uri() + "/"))
            try:
                outputs = verify(scratch, after, good, outputs, edit, state, version)
            except Difference as error:
                if not proof or name != names[-1] or error.check != "retained provider":
                    raise
                equal("control diff", error.diff, (source / "difference.patch").read_text())
                failure = error
            for key in inventories:
                if (scratch / key).read_bytes() != (source / key).read_bytes():
                    raise ValueError(f"{version} {name} has a stale {key}")
        if after.expected():
            good = after
        else:
            errors += 1
        state = after
    equal("stale provider control", proof, failure is not None)
    return errors, failure


def check_history(folder, version, seed, revision):
    lines = (folder / "seed.log").read_text().splitlines()
    history, proof = history_paths(folder, version, seed, lines)
    errors, _ = replay_steps(folder, history, version, generate(seed, EDITS))
    reduced = [{"op": "add", "value": "Removed"}, {"op": "delete", "value": None, "mutant": True}]
    original = [{"op": "model", "value": 13}, *reduced]
    _, failure = replay_steps(folder, proof, version, original, proof=True)
    replay = folder / proof.name / "replay"
    for path, edits in ((replay / "original", original), (replay, reduced)):
        data = read_manifest(path / "manifest.json", "integration/stateful.py")
        for field, value in dict(seed=seed, kotlin=version, edits=edits, passes=list(PASSES)).items():
            equal("reducer " + field, value, data[field])
        equal("reducer revision", revision, data["revision"])
        equal("control expected", failure.expected, (path / "expected.txt").read_text())
        equal("control actual", failure.actual, (path / "actual.txt").read_text())
    return errors


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--input", type=Path, required=True)
    parser.add_argument("--seed", required=True)
    parser.add_argument("--revision", required=True)
    args = parser.parse_args()
    if not re.fullmatch(r"[0-9]{1,9}", args.seed):
        parser.error("Use a one- to nine-digit seed")
    if not re.fullmatch(r"[0-9a-f]{40}", args.revision):
        parser.error("Use the full commit SHA")
    check_inventory(args.input, args.seed)
    seed = int(args.seed)
    for version in KOTLIN:
        prefix = f"seed-{args.seed}-{version}-"
        matched = sum(check_fuzz(args.input / (prefix + str(s)), version, seed, s, args.revision) for s in SHARDS)
        errors = check_history(args.input / (prefix + "history"), version, seed, args.revision)
        print(f"- Kotlin {version} matched {matched:,} observations from {PER_SHARD * len(SHARDS):,} programs. "
              f"Replayed {EDITS} edits with {errors} expected failures. Reproduced the stale provider control.")


if __name__ == "__main__":
    main()
