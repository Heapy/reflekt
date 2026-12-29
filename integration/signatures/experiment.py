"""Exploratory paired trials. Only compiler_campaign owns the mutation gate."""
from dataclasses import asdict
import json
import shutil
from pathlib import Path
from tempfile import TemporaryDirectory

import compiler_audit as audit
from compiler_campaign import build_plan, execution
from compiler_mutation.evidence import save
from compiler_mutation.plan import VERSIONS, digest, file_hash, java_tools, write_selection
from compiler_mutation.runner import Payload, artifact
from compiler_observability import write_map
from compiler_profile_evidence import decide
from compiler_profile_inputs import source_hashes
from fuzz.observations import compare
import replay
from signatures.fixtures import candidates, make_fixture, recipes
from signatures.runner import costs, reference, run, TrialError


PROFILE = "java-arrays"
CORPORA = {"training": "train", "unguided": "test", "guided": "test", "batch": "batch"}


def read(path):
    return json.loads(path.read_text())


def fixed_results(folder, plan):
    """Reconcile the existing fixed profile directly against its paired inventory and raw logs."""
    manifest = read(folder / "audit.json")
    if manifest["plan"] != digest(plan) or manifest["sources"] != source_hashes():
        raise ValueError("Stale array audit: repeat with the current compiler, classpaths and fixtures")
    keys = list(manifest["groups"][PROFILE])
    sites = audit.requests(plan, [PROFILE + "=" + ",".join(keys)])[PROFILE]
    if digest(sites) != digest(manifest["groups"][PROFILE]):
        raise ValueError("Array audit selected different sites")
    results, coverage = {}, {}
    for v in VERSIONS:
        def receipt(role):
            path = folder / v / PROFILE / role
            data = read(path / "receipt.json")
            if data.pop("logs") != {p.name: file_hash(p) for p in path.glob("*.log")}:
                raise ValueError(f"Stale array logs in {path}")
            if data["status"] == "ok":
                row = audit.observations(PROFILE, (path / "application.log").read_text(),
                                         {"ArrayViews": (path / "ArrayViews.log").read_text()}, role != "oracle", version=v)
                if data != dict(row, artifact=artifact(path / "classes"), caller=None):
                    raise ValueError(f"Stale array receipt in {path}")
            return data

        before = receipt("control")
        hits = audit.baseline(PROFILE, receipt("oracle"), before, receipt("coverage"), len(plan["selected"]))
        coverage[v] = hits["ArrayViews"]
        if before != receipt("restored"):
            raise ValueError("Array control did not reproduce")
        results[v] = {}
        for key, (slot, _) in sites.items():
            state = dict(status="uncovered")
            if slot in hits["ArrayViews"]:
                marked = receipt(key + "-marked")
                state = audit.classify(before, hits, slot, marked)
                if state["status"] == "repeat":
                    state = audit.classify(before, hits, slot, marked, receipt(key + "-plain"))
            results[v][key] = state
    if results != {v: read(folder / "outcomes.json")[v][PROFILE] for v in VERSIONS}:
        raise ValueError("Array results disagree with raw evidence")
    return sites, results, coverage


def paired(rows):
    a, b = (rows[v] for v in VERSIONS)
    if a != b:
        return "inconclusive"
    return a["status"] if a["status"] in ("value_change", "uncovered", "survived") else "inconclusive"


def split(fixed, sites):
    groups = {k: paired({v: fixed[v][k] for v in VERSIONS}) for k in sites}
    # Stratify before seeing any generated input. Keep inconclusive trials out of guidance.
    train, test = [], []
    for status in ("survived", "uncovered", "value_change"):
        keys = sorted(k for k in sites if groups[k] == status)
        train.extend(keys[::2])
        test.extend(keys[1::2])
    if not any(groups[k] == "survived" for k in test) or not any(groups[k] == "value_change" for k in train):
        raise ValueError("Audit needs two paired survivors and a paired positive control")
    return groups, train, test


def observe(src, folder, version, cp, libraries, plugin, reference):
    text, row = run(src, folder, version, cp, libraries, plugin, reference=reference)
    return dict(row, values={"application": text})


class ControlDifference(TrialError):
    """Keep both unmodified compilers' observations for ordinary product replay."""

    def __init__(self, src, root, seed, results):
        super().__init__(f"Unmutated product difference in {root}")
        self.src, self.root, self.seed, self.results = src, root, seed, results


def evaluate(src, root, cp, jar, payload, sites, limit, seed):
    before, references, libraries, controls = {}, {}, {}, {}
    variant = root / "variant.jar"
    for v in VERSIONS:
        folder = root / v
        libraries[v], ref = reference(src, folder, v, cp[v])
        references[v] = ref
        controls[v] = observe(src, folder / "control", v, cp[v], libraries[v], jar, ref)
        if controls[v]["hits"]["consumer"]:
            raise TrialError(f"Unexpected mutation markers in {folder}/control")
    baseline = {(v, "enabled"): (references[v], controls[v]["values"]["application"]) for v in VERSIONS}
    if any(ref != actual for ref, actual in baseline.values()):
        raise ControlDifference(src, root, seed, baseline)
    for v in VERSIONS:
        folder, control = root / v, controls[v]
        payload.write(v, variant)
        coverage = observe(src, folder / "coverage", v, cp[v], libraries[v], variant, references[v])
        if not coverage["hits"]["consumer"] or audit.strip(control) != audit.strip(coverage):
            raise TrialError(f"Instrumented control drift in {folder}")
        before[v] = control, coverage["hits"]

    def trial(key, arm):
        slot, owner = sites[key]
        rows = {}
        for v in VERSIONS:
            payload.write(v, variant, slot, owner, arm)
            try:
                rows[v] = observe(src, root / v / f"{key}-{arm}", v, cp[v], libraries[v], variant, references[v])
            except (TrialError, ValueError) as e:
                rows[v] = dict(status="trial_error", reason=str(e))
        return rows

    results = {}
    for key, (slot, _) in sites.items():
        reached = {v: slot in before[v][1]["consumer"] for v in VERSIONS}
        if not all(reached.values()):
            row = dict(status="uncovered")
        elif costs(root)["compilation_seconds"] >= limit:
            row = dict(status="budget")
        else:
            marked = trial(key, "marked")
            row = decide(before, slot, marked)
            if row["status"] == "repeat":
                row = decide(before, slot, marked, trial(key, "plain"))
            if row["status"] == "value_change":
                expected, actual = row.pop("witnesses")["application"]
                changes = compare(expected.splitlines(), actual)
                if any(d.actual.split("\t")[4] for d in changes):
                    row = dict(status="exception")
                else:
                    row["changes"] = [asdict(d) for d in changes]
        results[key] = dict(row, reached=reached)
        save(root / "results.json", results)
        print(root.name, key, row["status"], flush=True)
    for v in VERSIONS:
        if before[v][0] != observe(src, root / v / "restored", v, cp[v], libraries[v], jar, references[v]):
            raise TrialError(f"Restored compiler drift on {v}")
    variant.unlink()
    return results, {v: before[v][1]["consumer"] for v in VERSIONS}


def summary(groups, rows, cost, limit):
    found = {k for k, r in rows.items() if r["status"] == "value_change"}
    unresolved = {k for k, r in rows.items() if r["status"] not in ("survived", "uncovered", "value_change")}
    metrics = dict(unresolved=sorted(unresolved), costs=cost, within_budget=cost["compilation_seconds"] <= limit)
    if groups is None:
        # A standalone batch has no fixed baseline against which to claim new detections.
        return dict(detected=sorted(found), **metrics)
    known = {k for k in rows if groups[k] == "value_change"}
    new = found - known
    cpu = sum(v for k, v in cost.items() if k.endswith("_cpu"))
    return dict(new=sorted(new), lost=sorted(known - found - unresolved), retained=sorted(known & found),
                newly_reached=sorted(k for k, r in rows.items()
                if groups[k] == "uncovered" and all(r["reached"].values())),
                cpu_per_new=cpu / len(new) if new else None, **metrics)


def campaign(args, cp, compiler, jar, root):
    with TemporaryDirectory(dir=root) as tmp:
        work = Path(tmp)
        plan = build_plan(jar, cp, compiler, work, "full", timeout=None)
        coverage = {}
        if args.audit:
            sites, fixed, coverage[PROFILE] = fixed_results(args.audit, plan)
            groups, train, test = split(fixed, sites)
            details = dict(fixed=fixed, groups=groups, train=train, test=test, evaluation_seed=args.seed + 1)
            role, first = "training", {k: sites[k] for k in train}
        else:
            sites = audit.requests(plan, [PROFILE + "=" + args.sites])[PROFILE]
            details = dict(batch=list(sites))
            role, first = "batch", sites
        selected = {s["id"]: s for s in plan["sites"] if s["id"] in sites}
        save(root / "inventory.json", dict(plan=digest(plan), compiler=plan["compiler"], classpath=plan["classpath"],
             execution=execution(90), sites=selected, seed=args.seed, suite=args.suite,
             nullability=args.nullability, budget=args.budget, **details))
        selection = work / "selection.tsv"
        write_selection(plan, selection, {slot for slot, owner in sites.values()})
        java_tools(jar, compiler, work, selection)
        payload = Payload(jar, work)
        nullability = str(args.nullability).lower()
        settings = (args.count, 0, 1, nullability, args.suite)
        src = make_fixture(root / role, args.seed, "generate", *settings)
        frozen = {role: replay.digest(src)}
        save(root / "frozen.json", frozen)
        feedback, coverage[role] = evaluate(src, src.parent, cp, jar, payload, first, args.budget, args.seed)
        if not args.audit:
            report = summary(None, feedback, costs(src.parent), args.budget)
            save(root / "summary.json", report)
            write_map(root, plan, coverage)
            return int(not report["within_budget"] or bool(report["unresolved"]))
        training = {"p" + row.split(",")[0]: row for row in recipes(src)}
        witnesses = [training[key] for r in feedback.values()
                     for key in sorted({d["key"] for d in r.get("changes", [])})]
        seed = args.seed + 1
        corpora = {
            "current": make_fixture(root / "current", seed, "current", args.count),
            "unguided": make_fixture(root / "unguided", seed, "generate", *settings),
            "guided": make_fixture(root / "guided", seed, "guided", args.count, args.suite, nullability, *witnesses),
        }
        frozen.update({arm: replay.digest(src) for arm, src in corpora.items()})
        save(root / "frozen.json", frozen)
        report = {"training": summary(groups, feedback, costs(root / "training"), args.budget)}
        for arm, src in corpora.items():
            if frozen[arm] != replay.digest(src):
                raise ValueError("Frozen corpus changed")
            rows, coverage[arm] = evaluate(src, src.parent, cp, jar, payload,
                                           {k: sites[k] for k in test}, args.budget, seed)
            report[arm] = summary(groups, rows, costs(src.parent), args.budget)
            save(root / "comparison.json", report)
        write_map(root, plan, coverage)
        return int(any(not row["within_budget"] or row["unresolved"] for row in report.values()))


def witness(args):
    if args.replay_site:
        saved = read(args.replay_site / "reduction.json")
        src = args.replay_site.resolve() / "confirmation/fixture"
        if not saved["stable"] or saved["sha256"] != replay.digest(src):
            raise ValueError("Unstable or changed mutation witness")
        return saved, src, saved["site"], saved["target"], saved["seed"]

    corpus = args.corpus.resolve()
    inventory = read(corpus.parent / "inventory.json")
    src = corpus / "fixture"
    key = args.reduce_site
    selection = CORPORA[corpus.name]
    if key not in inventory.get(selection, []):
        raise ValueError("Site not evaluated on this split")
    seed = inventory["evaluation_seed" if selection == "test" else "seed"]
    if replay.digest(src) != read(corpus.parent / "frozen.json")[corpus.name]:
        raise ValueError("Frozen sources changed")
    result = read(corpus / "results.json")[key]
    if result["status"] != "value_change":
        raise ValueError("Reduction requires a paired, confirmed value change")
    changed = {d["key"] + "." + d["operation"]: d for d in result["changes"]}
    if args.observation and args.observation not in changed:
        raise ValueError(f"Unknown observation for {key}. Choose from {sorted(changed)}")
    target = changed[args.observation] if args.observation else result["changes"][0]
    return inventory, src, key, target, seed


def minimize_site(args, cp, compiler, jar, root):
    """Retest a named difference with both clean controls and the exact marked and plain mutant."""
    inventory, src, key, target, seed = witness(args)
    cases = () if args.replay_site else recipes(src)
    with TemporaryDirectory(dir=root) as tmp:
        work = Path(tmp)
        plan = build_plan(jar, cp, compiler, work, "full", timeout=None)
        if inventory["plan"] != digest(plan) or inventory["execution"] != execution(90):
            raise ValueError("Mutation inventory, artifact or JVM changed")
        sites = audit.requests(plan, [PROFILE + "=" + key])[PROFILE]
        selection = work / "selection.tsv"
        write_selection(plan, selection, {sites[key][0]})
        java_tools(jar, compiler, work, selection)
        payload = Payload(jar, work)

        def reproduces(fixture, dest):
            rows, _ = evaluate(fixture, dest, cp, jar, payload, sites, float("inf"), seed)
            return target in rows[key].get("changes", [])

        history = []
        seen = {tuple(cases)}
        while cases and len(history) < args.steps:
            choices = candidates(cases, target["key"], target["operation"])
            proposal = next((p for p in choices if p not in seen), None)
            if proposal is None:
                break
            seen.add(tuple(proposal))
            trial = root / f"step-{len(history)}"
            fixture = make_fixture(trial, seed, "render", *proposal)
            accepted = reproduces(fixture, trial)
            history.append(dict(cases=proposal, accepted=accepted))
            save(root / "history.json", history)
            if accepted:
                cases, src = proposal, fixture

        confirmation = root / "confirmation"
        shutil.copytree(src, confirmation / "fixture")
        src = confirmation / "fixture"
        stable = reproduces(src, confirmation)
        save(root / "reduction.json", dict(site=key, seed=seed, plan=inventory["plan"], execution=inventory["execution"],
             target=target, fixture=str(src.relative_to(root)), sha256=replay.digest(src), steps=len(history),
             costs=costs(root), stable=stable))
        return int(not stable)
