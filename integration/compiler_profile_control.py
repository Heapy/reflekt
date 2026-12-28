"""Freeze JVM inputs and one complete, verified control set per profile and K2 version."""
import json
from pathlib import Path
import shutil
import subprocess

import compiler_audit as audit
import compiler_campaign as campaign
import compiler_shards as shards
import compiler_profile_suite as suite
from compiler_mutation.evidence import save
from compiler_mutation.sources import source_tables
from compiler_mutation.plan import VERSIONS, digest, file_hash, java_tools, write_selection
from compiler_mutation.runner import Payload, artifact
from compiler_observability import write_map
from compiler_profile_evidence import record, replay
from compiler_profile_grade import REQUIRED
from compiler_profile_inputs import ADAPTER_PROFILES, PROFILE_NAMES, source_hashes
from compiler_profile_routes import history, route, summarize


def load(path):
    return json.loads(path.read_text())


def equal(left, right, field):
    if digest(left) != digest(right):
        raise ValueError(f"Different {field} in the profile audit")


def sources():
    here = Path(__file__).resolve().parent
    return source_hashes([here / "compiler_shards.py", *here.glob("compiler_profile*.py")])


def payload(plan, jar, compiler, work, slots):
    selected = work / "selection.tsv"
    write_selection(plan, selected, slots)
    java_tools(jar, compiler, work, selected)
    return Payload(jar, work)


def js_inputs(paths, folder, config=None):
    if config is not None:
        files = load(config)
        if set(files) != set(VERSIONS):
            raise ValueError("Both JS target libraries are required")
        folder.mkdir()
    for version in VERSIONS:
        target = folder / f"kotlin-stdlib-js-{version}.klib"
        if config is not None:
            row = files[version]
            if set(row) != {"js"} or Path(row["js"]).name != target.name:
                raise ValueError("Unexpected JS library")
            shutil.copyfile(row["js"], target)
        paths[version]["js"] = str(target)
    return dict(libraries=artifact(folder), node=subprocess.check_output(["node", "--version"], text=True).strip())


def controls(base, profiles, count, build=None):
    before = {name: {} for name in profiles}
    reach = {name: {} for name in profiles}
    for v in VERSIONS:
        root = base / v
        if build:
            paths, jar, coverage, instrumented = build
            root.mkdir(parents=True)
            cp = paths[v]
            coverage.write(v, instrumented)
        for name in profiles:
            if name == "suite":
                continue
            if build:
                audit.support(root, name, cp, jar)
            observations = []
            for label in ("oracle", "control", "coverage", "restored"):
                folder = root / name / label
                if build:
                    plugin = {"oracle": None, "coverage": instrumented}.get(label, jar)
                    record(cp, folder, name, plugin, root)
                observations.append(replay(folder, name, label, root))
            oracle, control, marked, restored = observations
            equal(control, restored, "restored control")
            hits = audit.baseline(name, oracle, control, marked, count)
            before[name][v] = control, hits
            reach[name][v] = sorted({slot for phase in hits.values() for slot in phase})
    if "suite" in profiles:
        before["suite"], reach["suite"] = suite.controls(base, count, build)
    return before, reach


def graded(options):
    return "hybrid" in options or "pilot" in options


def purpose(options):
    return "current-hybrid" if graded(options) else "alternatives-no-score"


def expand_profiles(names):
    profiles = [name for choice in names for name in (sorted(REQUIRED) if choice == "jvm" else [choice])]
    if not profiles or len(set(profiles)) != len(profiles) or set(profiles) - PROFILE_NAMES:
        raise ValueError("Expected distinct profile names")
    return profiles


def pack(args, bundle, work):
    profiles = expand_profiles(args.profiles)
    for count in (args.shards, args.hybrid, args.max_sites, args.per_site, args.pilot):
        if count is not None and (type(count) is not int or count < 1):
            raise ValueError("Shard and profile limits must be positive integers")
    options = dict(shards=args.shards, max_sites=args.max_sites, per_site=args.per_site)
    if args.pilot_sites is not None:
        options["pilot_sites"] = args.pilot_sites
    if args.pilot is not None:
        options["pilot"] = args.pilot
    if args.hybrid is not None:
        options["hybrid"] = args.hybrid
    if "suite" in profiles and not graded(options):
        raise ValueError("The multi-probe input requires a hybrid plan")
    pins = None if args.fresh else dict(plan=args.plan_id, results=args.results_sha, summary=args.summary_sha)
    previous = history(args.source, args.plan_id, args.results_sha, args.summary_sha) if pins else {}
    paths, compiler = campaign.inputs(args.inputs)
    if ADAPTER_PROFILES & set(profiles):
        audit.load_adapters(paths, args.adapters)
    jar = args.jar.resolve()
    plan = campaign.build_plan(jar, paths, compiler, work, "full")
    if args.pilot_sites and (len(set(args.pilot_sites)) != len(args.pilot_sites)
                             or set(args.pilot_sites) - set(plan["selected"])):
        raise ValueError("A targeted pilot needs distinct body IDs in the current compiler")
    bundle.mkdir(parents=True)
    identifier = shards.freeze(bundle / "compiler", plan, jar, paths, args.shards)
    if pins:
        original = bundle / "original"
        original.mkdir()
        for name in ("plan", "results", "summary"):
            shutil.copyfile(args.source / (name + ".json"), original / (name + ".json"))
        equal(previous, history(original, args.plan_id, args.results_sha, args.summary_sha), "archived census copy")
    js = js_inputs(paths, bundle / "js", args.js_inputs) if "js" in profiles else None
    coverage = payload(plan, jar, compiler, work, set())
    _, reach = controls(bundle / "controls", profiles, len(plan["selected"]), (paths, jar, coverage, work / "coverage.jar"))
    table = route(plan, reach, previous, profiles, **options)
    write_map(bundle, plan, reach)
    save(bundle / "routes.json", table)
    save(bundle / "budget.json", summarize(table, previous))
    manifest = dict(schema=1, purpose=purpose(options), compiler=identifier, profiles=profiles,
                    original=pins, options=options, launcher=sources(),
                    js=js, controls=artifact(bundle / "controls"), routes=digest(table))
    save(bundle / "manifest.json", manifest)
    return digest(manifest)


def restore(bundle, identifier, work):
    request = load(bundle / "manifest.json")
    if (digest(request) != identifier or request["schema"] != 1
            or request["purpose"] != purpose(request["options"]) or request["launcher"] != sources()):
        raise ValueError("The audit request, launcher, fixtures or trusted ID differ")
    profiles = request["profiles"]
    saved = request["original"]
    if saved is None and (bundle / "original").exists():
        raise ValueError("Unexpected historical census in a fresh bundle")
    previous = {} if saved is None else history(bundle / "original", saved["plan"], saved["results"], saved["summary"])
    plan, count, jar, paths = shards.restore(bundle / "compiler", request["compiler"])
    if request["options"]["shards"] != count:
        raise ValueError("The worker count differs from the frozen bundle")
    main = {"compiler", "dsl", "runtime", "full"}
    config = work / "inputs.json"
    save(config, {v: {k: cp for k, cp in row.items() if k in main} for v, row in paths.items()})
    local, compiler = campaign.inputs(config)
    if ADAPTER_PROFILES & set(profiles):
        adapters = work / "adapters.json"
        save(adapters, {v: {k: cp for k, cp in row.items() if k not in main} for v, row in paths.items()})
        audit.load_adapters(local, adapters)
    equal(plan, campaign.build_plan(jar, local, compiler, work, "full"), "compiler sources, inventory or host")
    if "js" in profiles:
        equal(js_inputs(local, bundle / "js"), request["js"], "JS libraries or host")
    equal(artifact(bundle / "controls"), request["controls"], "control artifacts")
    before, reach = controls(bundle / "controls", profiles, len(plan["selected"]))
    table = route(plan, reach, previous, profiles, **request["options"])
    if digest(table) != request["routes"]:
        raise ValueError("Profile coverage or profile selection changed")
    equal(table, load(bundle / "routes.json"), "saved routes")
    equal(summarize(table, previous), load(bundle / "budget.json"), "job budget")
    write_map(work, plan, reach)
    for name in ("observability.json", "observability.tsv", *(key + ".tsv" for key in source_tables(plan))):
        shards.checked(bundle / name, file_hash(work / name))
    return plan, table, before, previous, local, compiler, jar, count
