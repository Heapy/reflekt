"""Generate and independently replay inherited Full API signatures on both K2 versions."""
from argparse import ArgumentParser, BooleanOptionalAction
from dataclasses import asdict
import os
import shutil
from pathlib import Path
import subprocess
from tempfile import TemporaryDirectory

import replay
from compiler_campaign import inputs
from compiler_mutation.evidence import save
from compiler_mutation.plan import ROOT, TOOLS, VERSIONS, digest
from decision_trace import read_trace, same_sites
from fuzz.observations import compare
from optimization_matrix import variants
from signatures.fixtures import candidates, make_fixture, recipes
from signatures.runner import costs, extraction_skip, reference, run, TrialError

SCRIPT = "integration/signature_testing.py"
INPUTS = TOOLS / "build/inputs.json"


def compiler_jar():
    jar, = (ROOT / "compiler/build/libs").glob("reflekt-compiler-k250-[0-9]*-SNAPSHOT.jar")
    return jar


def artifacts(cp, jar):
    return [jar, *(Path(p) for v in VERSIONS for name in sorted(cp[v]) for p in cp[v][name].split(os.pathsep))]


def check(src, root, cp, jar, modes, binary=False):
    results = {}
    for version in VERSIONS:
        folder = root / version
        libraries, ref = reference(src, folder, version, cp[version], jar if binary else None)
        baseline = None
        for mode in modes:
            actual, row = run(src, folder / mode, version, cp[version], libraries, jar, mode, ref)
            decisions = read_trace(row["trace"])
            if baseline is not None:
                same_sites(baseline, decisions)
            baseline = decisions
            results[version, mode] = ref, actual
    return results


def differences(results):
    return [(v, mode, diff) for (v, mode), (ref, actual) in results.items()
            for diff in compare(ref.splitlines(), actual)]


def matching_differences(results, target):
    """Keep the original version split, including a clean second compiler for a unilateral bug."""
    _, mode, diff = target
    return {v: d for v, m, d in differences(results)
            if m == mode and (d.key, d.operation) == (diff.key, diff.operation)}


def transcripts(results, mode):
    return {v: [digest(text) for text in results[v, mode]] for v in VERSIONS}


def reduce_failure(root, cases, seed, cp, jar, binary, target, original, limit):
    version, mode, diff = target
    history = []

    def store(name, src, results):
        ref, actual = results[version, mode]
        replay.record(root / name, fixture=src, seed=seed, kotlin=version, passes=variants()[mode],
                      classpath=artifacts(cp, jar), edits=history.copy(), expected=ref, actual=actual,
                      command=["python3", SCRIPT, "--replay", "{manifest}"], check=f"{diff.key}.{diff.operation}",
                      layout=dict(mode=mode, binary=binary, transcripts=transcripts(results, mode)))

    src, results = original
    wanted = matching_differences(results, target)
    store("raw", src, results)
    seen = {tuple(cases)}
    while cases and len(history) < limit:
        for proposal in candidates(cases, diff.key, diff.operation):
            if tuple(proposal) in seen:
                continue
            seen.add(tuple(proposal))
            trial = root / f"step-{len(history)}"
            fixture = make_fixture(trial, seed, "render", *proposal)
            if binary and (reason := extraction_skip(fixture)):
                history.append(dict(cases=proposal, accepted=False, skipped=reason))
                save(root / "history.json", history)
                if len(history) >= limit:
                    break
                continue
            attempt = check(fixture, trial, cp, jar, [mode], binary)
            accepted = matching_differences(attempt, target) == wanted
            history.append(dict(cases=proposal, accepted=accepted))
            save(root / "history.json", history)
            if accepted:
                cases, src, results = proposal, fixture, attempt
                break
            if len(history) >= limit:
                break
        else:
            break
    repeated = check(src, root / "confirmation", cp, jar, [mode], binary)
    stable = all(repeated[v, mode] == results[v, mode] for v in VERSIONS)
    store("reduced" if stable else "quarantine", src, repeated if stable else results)
    save(root / "reduction.json", dict(stable=stable, steps=len(history), costs=costs(root)))


def replay_signatures(path):
    data = replay.read_failure(path, SCRIPT)
    mode = data["layout"]["mode"]
    if data["passes"] != variants()[mode] or data["kotlin"] not in VERSIONS:
        raise ValueError("Invalid pass configuration or compiler")
    replay.publish(data, ":reflekt-compiler:k250Jar")
    subprocess.run(["./gradlew", "-p", "integration/compiler_mutation", "mutationInputs"], cwd=ROOT, check=True)
    cp, _ = inputs(INPUTS)
    jar = compiler_jar()
    replay.check_classpath(data, artifacts(cp, jar))
    with TemporaryDirectory() as work:
        result = check(path.parent / "fixture", Path(work), cp, jar, [mode], data["layout"]["binary"])
    ref, actual = result[data["kotlin"], mode]
    recorded = data["layout"].get("transcripts")
    current = transcripts(result, mode)
    if ref != (path.parent / "expected.txt").read_text() or (
            recorded and any(current[v][0] != recorded[v][0] for v in VERSIONS)):
        return replay.Outcome.ERROR
    if not differences(result):
        return replay.Outcome.CLEAN
    if recorded and recorded != current:
        return replay.Outcome.DIFFERENT
    if ref != actual and actual == (path.parent / "actual.txt").read_text():
        return replay.Outcome.REPRODUCED
    return replay.Outcome.DIFFERENT


def explore(args, cp, jar, root):
    src = make_fixture(root, args.seed, "generate", args.count, args.shard, args.shards,
                       str(args.nullability).lower(), args.suite)
    cases = recipes(src)
    modes = list(variants()) if args.passes else ["enabled"]
    save(root / "inputs.json", dict(classpath=replay.artifacts(artifacts(cp, jar)), toolchain=replay.toolchain(),
                                    revision=replay.revision(), modes={m: variants()[m] for m in modes}))
    source = check(src, root / "source", cp, jar, modes)
    layouts = [("source", source)]
    skipped = extraction_skip(src) if args.binary else None
    if args.binary and not skipped:
        binary = check(src, root / "binary", cp, jar, modes, True)
        if any(source[k][0] != binary[k][0] for k in source):
            raise TrialError("Parent extraction changed Full semantics")
        layouts.append(("binary", binary))
    elif args.binary:
        save(root / "skipped.json", dict(binary=skipped))
    return report_results(args, cp, jar, root, src, args.seed, cases, layouts)


def report_results(args, cp, jar, root, src, seed, cases, layouts):
    failed = []
    count = len(cases) or len(list(src.glob("Full[0-9]*.kt")))
    for name, result in layouts:
        for v, mode, diff in differences(result):
            failed.append(dict(layout=name, kotlin=v, mode=mode, **asdict(diff)))
    save(root / "summary.json", dict(differences=failed, costs=costs(root), programs=count))
    if failed:
        # Bound reduction separately from the discovery budget. Keep all differences above.
        for name, result in layouts:
            seen = set()
            for target in differences(result):
                _, mode, diff = target
                identity = (mode, diff.operation, diff.expected, diff.actual)
                if identity in seen or len(seen) >= args.witnesses:
                    continue
                seen.add(identity)
                reduce_failure(root / "failures" / name / str(len(seen)), cases, seed, cp, jar,
                               name == "binary", target, (src, result), args.steps)
    print(f"{count} cases, {len(failed)} differences. See {root / 'summary.json'}")
    return int(bool(failed))


def main():
    parser = ArgumentParser(description=__doc__)
    parser.add_argument("--out", type=Path)
    action = parser.add_mutually_exclusive_group()
    action.add_argument("--replay", type=Path)
    parser.add_argument("--jar", type=Path)
    action.add_argument("--platform-regression", action="store_true")
    action.add_argument("--reduce-site", help="Paired mutant ID to isolate and recheck from --corpus")
    action.add_argument("--replay-site", type=Path, help="Recheck a saved reduction directory on both targets")
    parser.add_argument("--observation", help="Select a particular key.operation for --reduce-site")
    parser.add_argument("--corpus", type=Path)
    action.add_argument("--audit", type=Path, help="Compare generators using a frozen java-arrays audit")
    action.add_argument("--sites", help="Test one generated batch against comma-separated compiler site IDs")
    parser.add_argument("--budget", type=int, default=180, help="Compiler seconds per arm")
    parser.add_argument("--seed", type=int, default=21)
    parser.add_argument("--count", type=int, default=6)
    parser.add_argument("--suite", choices=("arrays", "substitutions", "defaults", "relays", "declarations", "mixed"),
                        default="arrays")
    parser.add_argument("--shards", type=int, default=1)
    parser.add_argument("--shard", type=int, default=0)
    parser.add_argument("--passes", action="store_true")
    parser.add_argument("--binary", action="store_true")
    parser.add_argument("--nullability", action=BooleanOptionalAction, default=True,
                        help="Include recursive isMarkedNullable in type shapes (default: enabled)")
    parser.add_argument("--steps", type=int, default=12)
    parser.add_argument("--witnesses", type=int, default=1)
    args = parser.parse_args()
    if bool(args.reduce_site) != bool(args.corpus):
        parser.error("--reduce-site and --corpus must be used together")
    if args.observation and not args.reduce_site:
        parser.error("--observation requires --reduce-site")
    if args.replay:
        return replay.guarded(replay_signatures, args.replay.resolve())
    if not args.out or args.steps < 0 or args.witnesses < 1:
        parser.error("Supply a fresh --out, nonnegative steps and positive witnesses")
    out = args.out.resolve()
    out.mkdir(parents=True)
    cp, compiler = inputs(INPUTS)
    jar = args.jar.resolve() if args.jar else compiler_jar()
    if args.platform_regression:
        src = out / "fixture"
        shutil.copytree(ROOT / "integration/compiler_oracles/platform", src)
        shutil.copy(ROOT / "integration/fuzz/Trace.kt", src)
        (src / "Full.kt").write_text("package harness\nfun main() = generated.p0.full()\n")
        results = check(src, out, cp, jar, ["enabled"])
        return report_results(args, cp, jar, out, src, args.seed, (), [("source", results)])
    experiment = args.audit is not None or args.sites is not None
    if args.reduce_site or args.replay_site or experiment:
        from signatures.experiment import campaign, ControlDifference, CORPORA, minimize_site
        if args.corpus and args.corpus.name not in CORPORA:
            parser.error("Supply --corpus pointing to one of " + ", ".join(CORPORA))
        if experiment and (args.shards != 1 or args.shard or args.binary or args.passes or args.budget <= 0):
            parser.error("Mutation trials need an unsharded source batch, default passes and a positive budget")
        if args.audit and args.count < 2:
            parser.error("Audit comparisons need at least two cases")
        try:
            action = campaign if experiment else minimize_site
            return action(args, cp, compiler, jar, out)
        except ControlDifference as error:
            print(error)
            # The existing generator has no Kotlin recipes. Site replay must also remain generator-free.
            cases = recipes(error.src) if not args.replay_site and (error.src / "recipes.csv").exists() else ()
            return report_results(args, cp, jar, error.root, error.src, error.seed, cases, [("source", error.results)])
    return explore(args, cp, jar, out)


if __name__ == "__main__":
    raise SystemExit(main())
