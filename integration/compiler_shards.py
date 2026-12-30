"""Distribute one immutable compiler campaign to isolated workers with local classpaths."""
from argparse import ArgumentParser
import json
import os
from pathlib import Path
import shutil
from tempfile import TemporaryDirectory

import compiler_campaign as campaign
from compiler_mutation.evidence import GATE_HELP, save
from compiler_mutation.plan import TOOLS, digest, file_hash


def checked(path, expected):
    if file_hash(path) != expected:
        raise ValueError(f"Changed control input: {path}")
    return path


def freeze(folder, plan, jar, paths, shards):
    campaign.selection(plan, 0, shards)
    folder.mkdir(parents=True)
    checked(shutil.copyfile(jar, folder / "compiler.jar"), plan["compiler"])
    save(folder / "plan.json", plan)
    names = {}
    for version, row in paths.items():
        names[version] = {}
        for kind, cp in row.items():
            files = [Path(p) for p in cp.split(os.pathsep)]
            for src, sha in zip(files, plan["classpath"][version][kind], strict=True):
                target = folder / "lib" / sha / src.name
                if not target.exists():
                    target.parent.mkdir(parents=True, exist_ok=True)
                    checked(shutil.copyfile(src, target), sha)
            names[version][kind] = [p.name for p in files]
    manifest = dict(schema=1, launcher=file_hash(Path(__file__)), plan=digest(plan), shards=shards, names=names)
    save(folder / "manifest.json", manifest)
    return digest(manifest)


def restore(folder, identifier):
    manifest = json.loads((folder / "manifest.json").read_text())
    plan = json.loads((folder / "plan.json").read_text())
    if (digest(manifest) != identifier or manifest["schema"] != 1 or manifest["plan"] != digest(plan)
            or manifest["launcher"] != file_hash(Path(__file__))):
        raise ValueError("The dispatcher ID, launcher, manifest or plan differs")
    shards = manifest["shards"]
    campaign.selection(plan, 0, shards)
    jar = checked(folder / "compiler.jar", plan["compiler"])
    paths = {}
    for version, row in plan["classpath"].items():
        paths[version] = {}
        for kind, hashes in row.items():
            names = manifest["names"][version][kind]
            files = []
            for name, sha in zip(names, hashes, strict=True):
                if Path(name).name != name or not name.endswith(".jar") or os.pathsep in name:
                    raise ValueError(f"Invalid control filename: {name}")
                files.append(str(checked(folder / "lib" / sha / name, sha)))
            paths[version][kind] = os.pathsep.join(files)
    return plan, shards, jar, paths


def dispatch(args, work):
    bundle = args.bundle.resolve()
    if args.action == "pack":
        paths, compiler = campaign.inputs(args.inputs)
        jar = args.jar.resolve()
        plan = campaign.build_plan(jar, paths, compiler, work, args.population)
        print(freeze(bundle, plan, jar, paths, args.shards))
        return 0
    plan, count, jar, local = restore(bundle, args.id)
    out = args.out.resolve()
    if out == bundle or bundle in out.parents:
        raise ValueError("Keep the control bundle separate from results")
    if args.action == "run":
        campaign.selection(plan, args.shard, count)
    elif args.gate and plan["population"] != "full":
        raise ValueError("The score gate requires a full census")
    config = work / "inputs.json"
    save(config, local)
    paths, compiler = campaign.inputs(config)
    if campaign.build_plan(jar, paths, compiler, work, plan["population"]) != plan:
        raise ValueError("The control does not match the worker sources or classpath")
    out.mkdir(parents=True, exist_ok=True)
    if args.action == "run":
        campaign.run(plan, out, paths, compiler, jar, work, args.shard, count)
        return 0
    result = campaign.merge(plan, out, count, args.gate)
    save(out / "plan.json", plan)
    save(out / "manifest.json", json.loads((bundle / "manifest.json").read_text()))
    (out / "methods.tsv").write_text("version\towner\tmethod\tdescriptor\tscope\tsource\tcandidates\n"
                                      + "\n".join(plan["methods"]) + "\n")
    return result


def main():
    parser = ArgumentParser(description=__doc__)
    parser.add_argument("--bundle", type=Path, required=True)
    actions = parser.add_subparsers(dest="action", required=True)
    pack = actions.add_parser("pack")
    pack.add_argument("--jar", type=Path, required=True)
    pack.add_argument("--inputs", type=Path, default=TOOLS / "build/inputs.json")
    pack.add_argument("--population", choices=("pilot", "full"), required=True)
    pack.add_argument("--shards", type=int, required=True)
    worker = actions.add_parser("run")
    worker.add_argument("--shard", type=int, required=True)
    merge = actions.add_parser("merge")
    merge.add_argument("--gate", action="store_true", help=GATE_HELP)
    for action in (worker, merge):
        action.add_argument("--id", required=True)
        action.add_argument("--out", type=Path, required=True)
    args = parser.parse_args()
    with TemporaryDirectory(prefix="compiler-shards-") as directory:
        return dispatch(args, Path(directory))


if __name__ == "__main__":
    raise SystemExit(main())
