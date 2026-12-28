"""Run typed batches and retain portable, executable counterexamples."""
from contextlib import redirect_stdout
from dataclasses import asdict, dataclass
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile

from generate import seeded
from gradle_preflight import consumer_help, wrapper
from replay import Outcome, check_classpath, guarded, publish, read_manifest, record
from .build import BuildError, KOTLIN, ROOT, build, classpath, compiler_properties, prepare, run, variants, verify_bytecode
from .observations import Difference, compare, expected
from .programs import FIXED, SURFACES, Fixture, render
from .reducer import minimize

COMMAND = ["python3", "integration/fuzz.py", "--replay", "{manifest}"]
ERRORS = (BuildError, RuntimeError, ValueError, subprocess.SubprocessError)


def batches(count: int, shards: int, selected: list[int], size: int):
    if not 0 < shards <= count or size < 1:
        raise ValueError("Require 0 < shards <= count and a positive batch size")
    groups = sorted(selected) if selected else range(shards)
    if len(set(groups)) != len(groups) or groups[0] < 0 or groups[-1] >= shards:
        raise ValueError("Select distinct, zero-based shards")
    # Contiguous shards preserve the mix of families, unlike ordinal % shards.
    for shard in groups:
        start, stop = count * shard // shards, count * (shard + 1) // shards
        for offset in range(start, stop, size):
            yield range(offset, min(offset + size, stop))


@dataclass
class Result:
    surface: str
    mode: str
    reference: str
    actual: str
    mismatches: list[Difference]
    files: list[Path]


def evaluate(project, version, modes, surfaces=SURFACES):
    build(project, version, modes)
    for module in ("oracle", *modes):
        verify_bytecode(project, module)
    for surface in surfaces:
        baseline = classpath(project, version, "oracle", surface)
        reference = run(baseline, surface)
        wanted = expected(project / "fixture", version, surface, reference)
        for mode in modes:
            probe = classpath(project, version, mode, surface)
            actual = run(probe, surface)
            yield Result(surface, mode, reference, actual, compare(wanted, actual), baseline + probe)


def checked_results(project, version, modes, surfaces=SURFACES):
    pending = {(api, mode) for api in surfaces for mode in modes}
    for result in evaluate(project, version, modes, surfaces):
        key = result.surface, result.mode
        if key not in pending:
            raise ValueError(f"Unexpected result {key}")
        pending.remove(key)
        yield result
    if pending:
        raise ValueError(f"Missing results {sorted(pending)}")


def write_sources(project: Path, case: Fixture):
    fixture = project / "fixture"
    # This project is a private TemporaryDirectory. A prior, larger batch must leave no declarations.
    if fixture.exists():
        shutil.rmtree(fixture)
    render(case, fixture)


def failure_folder(version: str, seed: int, first: int):
    folder = ROOT / "build/fuzz-failures"
    folder.mkdir(parents=True, exist_ok=True)
    return Path(tempfile.mkdtemp(prefix=f"{version}-{seed}-{first}-", dir=folder))


def show(result: Result):
    for diff in result.mismatches[:5]:
        print(f"{result.mode}/{result.surface} {diff.key}.{diff.operation}\n"
              f"- {diff.expected}\n+ {diff.actual}", file=sys.stderr, flush=True)


def reduce_failure(project, case, seed, version, failure):
    target = failure.mismatches[0]
    surface, mode = failure.surface, failure.mode
    ordinals = [p.number for p in case.programs]
    out = failure_folder(version, seed, ordinals[0])
    metadata = {"kind": "comparison", "programs": ordinals, "surface": surface, "mode": mode,
                "target": asdict(target)}

    def save(folder, result, edits):
        record(folder, fixture=project / "fixture", seed=seed, kotlin=version, passes=variants()[mode],
               classpath=result.files, edits=[metadata, *edits], expected=result.reference,
               actual=result.actual, command=COMMAND)

    def evaluate_trial(trial):
        write_sources(project, trial)
        return next(evaluate(project, version, [mode], [surface]))

    # Preserve the first failure even if reducing it exposes flakiness.
    save(out / "original", failure, [])
    rejected = 0

    def compare_trial(trial):
        nonlocal rejected
        try:
            return evaluate_trial(trial).mismatches
        except ERRORS as error:
            rejected += 1
            metadata = {"kind": "execution", "programs": [p.number for p in trial.programs],
                        "modes": [mode], "surface": surface}
            record(out / "rejected" / str(rejected), fixture=project / "fixture", seed=seed, kotlin=version,
                   passes=variants()[mode], classpath=sorted(project.glob("*/build/bundle/*.jar")),
                   edits=[metadata], expected="Successful compilation and complete oracle output",
                   actual=f"{type(error).__name__}: {error}", command=COMMAND)
            return []

    if target not in evaluate_trial(case).mismatches:
        raise RuntimeError(f"Unstable original failure for {target.key}.{target.operation}, saved in {out}")
    smallest, edits, target = minimize(case, surface, target, compare_trial)
    reduced = evaluate_trial(smallest)
    if target not in reduced.mismatches:
        raise RuntimeError(f"Unstable failure for {target.key}.{target.operation}, original saved in {out}")
    print(f"Reduced {len(case.programs)} programs to {len(smallest.programs)} in {len(edits)} edits", flush=True)
    metadata["target"] = asdict(target)
    save(out, reduced, edits)
    for other in KOTLIN:
        if other != version:
            result = next(evaluate(project, other, [mode], [surface]))
            (out / f"{other}.expected.txt").write_text(result.reference)
            (out / f"{other}.actual.txt").write_text(result.actual)
            show(result)
            outcome = "same mismatch" if target in result.mismatches else (
                "different mismatch" if result.mismatches else "matched")
            print(f"Reduced fixture on Kotlin {other}: {outcome}", flush=True)


def replay(path: Path) -> int:
    return guarded(replay_fixture, path)


def replay_fixture(path: Path):
    data = read_manifest(path, COMMAND[1])
    options = data["edits"][0]
    seed, original = data["seed"], data["kotlin"]
    if original not in KOTLIN:
        raise ValueError(f"Unsupported Kotlin {original}")
    if options["kind"] not in ("comparison", "execution"):
        raise ValueError("Unknown failure kind")
    semantic = options["kind"] == "comparison"
    modes = [options["mode"]] if semantic else options["modes"]
    surfaces = [options["surface"]] if "surface" in options else SURFACES
    if not modes or not all(name in variants() for name in modes) or data["passes"] != variants()[modes[0]]:
        raise ValueError("The recorded optimizer configuration is unavailable")
    if not all(surface in SURFACES for surface in surfaces):
        raise ValueError("Unknown reflection API in manifest")
    target = None
    if semantic:
        target = Difference(**options["target"])
        recorded = (path.parent / "expected.txt").read_text()
        wanted = expected(path.parent / "fixture", original, options["surface"], recorded)
        if target not in compare(wanted, (path.parent / "actual.txt").read_text()):
            raise ValueError("The recorded target is absent from the saved transcripts")
    publish(data)
    outcome = Outcome.CLEAN
    with tempfile.TemporaryDirectory(prefix="fuzz-replay-", dir=ROOT / "build") as directory:
        project = Path(directory)
        prepare(project, modes)
        shutil.copytree(path.parent / "fixture", project / "fixture")
        for version in sorted(KOTLIN, key=lambda v: v != original):
            print(f"Replay seed {seed} on Kotlin {version}", flush=True)
            current = Outcome.CLEAN
            try:
                for result in checked_results(project, version, modes, surfaces):
                    if semantic and version == original:
                        check_classpath(data, result.files)
                        if result.reference != recorded:
                            raise ValueError("Original reference output changed")
                    show(result)
                    if result.mismatches:
                        same = target in result.mismatches and (version == original or outcome == Outcome.REPRODUCED)
                        current = max(current, Outcome.REPRODUCED if same else Outcome.DIFFERENT)
                if not semantic and version == original:
                    check_classpath(data, sorted(project.glob("*/build/bundle/*.jar")))
            except ERRORS as error:
                print(error, file=sys.stderr)
                current = Outcome.ERROR
            print(f"Kotlin {version}: {current.name}", flush=True)
            outcome = max(outcome, current)
    return outcome


def check(seed, version, modes, plan):
    total = 0
    with tempfile.TemporaryDirectory(prefix="fuzz-", dir=ROOT / "build") as directory:
        project = Path(directory)
        prepare(project, modes)
        # Preserve the exact observation log even when Gradle reports a throttled download.
        with redirect_stdout(sys.stderr):
            consumer_help([wrapper(ROOT)], project, compiler_properties(version))
        for ids in plan:
            print(f"Kotlin {version}, seed {seed}, programs {ids.start}..{ids.stop - 1}", flush=True)
            case = Fixture(tuple(seeded(seed, i) for i in ids), tuple(FIXED) if 0 in ids else ())
            write_sources(project, case)
            try:
                for result in checked_results(project, version, modes):
                    if result.mismatches:
                        break
                    total += len(result.actual.splitlines())
                else:
                    continue
            except ERRORS as error:
                # A crash, missing output or invalid oracle is itself a failure, never a successful reduction.
                record(failure_folder(version, seed, ids.start), fixture=project / "fixture", seed=seed,
                       kotlin=version, passes=variants()[modes[0]], classpath=sorted(project.glob("*/build/bundle/*.jar")),
                       edits=[{"kind": "execution", "programs": list(ids), "modes": modes}],
                       expected="Successful compilation and complete oracle output", actual=str(error),
                       command=COMMAND)
                raise
            show(result)
            reduce_failure(project, case, seed, version, result)
            return 1
    print(f"Matched {total} observations from {sum(map(len, plan))} programs in {len(modes)} modes")
    return 0
