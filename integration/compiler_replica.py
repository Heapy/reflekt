"""Run a diagnostic replication separately from the original compiler mutation score."""
import argparse
import json
from pathlib import Path
from tempfile import TemporaryDirectory

from compiler_campaign import build_plan, inputs
from compiler_mutation.evidence import execute, read, save
from compiler_mutation.plan import VERSIONS, digest, file_hash, java_tools, write_selection
from compiler_mutation.runner import Payload, prepare_inputs, run_program


# One positive control, two new exception shapes, a linkage negative control,
# two public REPORT contract failures and two explicit source rejections.
CASES = {
    "0360d81f5debddca3d95bd1f": "constructor.binary",
    "04248f557e683b91b79292d4": "literal.ctor",
    "348efdbf7c7c97c963a33203": "constructor.defaults",
    "6391be064492f94dbe51656e": "portable.create",
    "08a93156e554d9cfa96c9177": "report.java",
    "2ab15ac570f835fa64f3fe8d": "report.java",
    "0468ddc6130ae59a1e44015f": "portable.subtypes",
    "0c1ec7c65140dd22c732ac6d": "class.dynamic",
}


def source_plan(source, expected):
    value = json.loads((source / "plan.json").read_text())
    if digest(value) != expected or value["population"] != "full":
        raise ValueError("Expected the pinned full campaign plan")
    if set(CASES) - set(value["selected"]):
        raise ValueError("The fixed diagnostic cases do not belong to this campaign")
    return value


def check_replica(original, local):
    # A local replication can have a different host. It cannot be merged back as a campaign shard.
    if original["execution"]["timeout"] != local["execution"]["timeout"]:
        raise ValueError("Replication timeout changed")
    if local != dict(original, execution=local["execution"]):
        raise ValueError("Control JAR, K2 classpaths, inventory, sources or probes differ from the original plan")


def isolated(inputs, folder, plugin, scenario, timeout):
    target = folder / "isolated" / scenario
    target.mkdir(parents=True)
    log = target / "application.log"
    status = run_program(inputs, folder, plugin, min(30, timeout), scenario=scenario, logfile=log)
    if status != 0:
        raise ValueError(f"Clean control failed in {target}")
    save(target / "receipt.json", dict(scenario=scenario, application=status, sha256=file_hash(log)))


def execute_controls(paths, out, jar, tag, timeout):
    for version, cp in paths.items():
        folder = out / version / tag
        execute(cp, folder, jar, timeout, keep=True)
        if read(folder, "oracle" if jar is None else "control")["status"] != "ok":
            raise ValueError(f"Unmutated compilation failed in {folder}")
        for scenario in sorted(set(CASES.values())):
            isolated(cp, folder, jar, scenario, timeout)
        print(version, tag, flush=True)


def replicate(source, expected, jar, classpaths, out):
    if out.resolve().is_relative_to(source.resolve()):
        raise ValueError("Use a fresh output directory outside the original campaign")
    original = source_plan(source, expected)
    timeout = original["execution"]["timeout"]
    paths, compiler = inputs(classpaths)
    out.mkdir(parents=True)
    with TemporaryDirectory(prefix="replica-", dir=out) as name:
        work = Path(name)
        local = build_plan(jar, paths, compiler, work, "full", timeout)
        check_replica(original, local)
        slots = {key: original["selected"].index(key) for key in CASES}
        sites = {s["id"]: s for s in original["sites"]}
        request = work / "selection.tsv"
        write_selection(original, request, set(slots.values()))
        java_tools(jar, compiler, work, request)
        payload = Payload(jar, work)
        paths = prepare_inputs(paths, work)
        save(out / "local-plan.json", local)
        evidence = dict(schema=1, original=expected, replica=digest(local), cases=CASES,
                        launcher=file_hash(Path(__file__)), classes={})
        execute_controls(paths, out, None, "oracle", timeout)
        execute_controls(paths, out, jar, "before", timeout)
        for key, scenario in CASES.items():
            slot = slots[key]
            evidence["classes"][key] = {}
            for version, cp in paths.items():
                variant = work / "mutant.jar"
                payload.write(version, variant, slot, sites[key]["owner"], "plain")
                evidence["classes"][key][version] = file_hash(work / "plain" / version / f"{slot}.class")
                for attempt in ("first", "second"):
                    folder = out / version / key / attempt
                    execute(cp, folder, variant, timeout, scenario=scenario, reference=out / version / "before")
                    print(key, version, attempt, flush=True)
        execute_controls(paths, out, jar, "after", timeout)
        save(out / "replica.json", evidence)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--source", type=Path, required=True)
    parser.add_argument("--plan-id", required=True)
    parser.add_argument("--jar", type=Path, required=True)
    parser.add_argument("--inputs", type=Path, required=True)
    parser.add_argument("--out", type=Path, required=True)
    args = parser.parse_args()
    replicate(args.source, args.plan_id, args.jar.resolve(), args.inputs, args.out.resolve())


if __name__ == "__main__":
    main()
