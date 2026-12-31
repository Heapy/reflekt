"""Report incremental mutation detection in new or changed JVM methods. Advisory only."""
from argparse import ArgumentParser
from collections import Counter, defaultdict
from fractions import Fraction
import json
from pathlib import Path
from typing import NamedTuple

from compiler_branch_paths import default_asm, scan_payloads
from compiler_control_review import load_dispatch, scheduled_witnesses
from compiler_mutation.evidence import requirements
from compiler_mutation.plan import VERSIONS, digest
from compiler_observability import source_locations
from compiler_pilot_deltas import replay
from compiler_profile_grade import CHANGES, PUBLIC, STATUSES, check_coverage, suite_witness
from compiler_profile_hybrid import plan_inputs
from compiler_profile_inputs import PROFILE_NAMES
from compiler_profile_routes import passes


def method(site):
    return site["owner"], site["method"], site["descriptor"]


def load_inventory(spec, asm):
    path, jar, pin = spec
    plan = json.loads(Path(path).read_bytes())
    fingerprints = {}
    for line in scan_payloads(plan, pin, Path(jar), asm, "MethodFingerprints.java"):
        version, owner, name, descriptor, fingerprint = line.split("\t")
        key = (owner, name, descriptor), version
        if key in fingerprints or version not in VERSIONS:
            raise ValueError("Duplicate method or unexpected compiler version")
        fingerprints[key] = fingerprint
    return plan, fingerprints


def index(plan, fingerprints):
    bodies = [s for s in plan["sites"] if s["scope"] == "body"]
    ids = {s["id"] for s in bodies}
    if (plan["population"] != "full" or plan["versions"] != list(VERSIONS) or not ids
            or sorted(ids) != plan["selected"] or len(ids) != len(bodies)):
        raise ValueError("Expected the complete paired mutation inventory")
    groups = defaultdict(list)
    for site in bodies:
        key = method(site)
        if set(site["targets"]) != set(VERSIONS) or any((key, v) not in fingerprints for v in VERSIONS):
            raise ValueError("Missing method or target for a body site")
        groups[key].append(site)
    return groups


def positions(sites):
    # Raw ASM offsets include debug nodes. Rank mutation points separately on each K2.
    ranks = {}
    for version in VERSIONS:
        order = sorted((s["targets"][version]["instruction"], s["id"]) for s in sites)
        if len({offset for offset, _ in order}) != len(order):
            raise ValueError("Duplicate mutation position")
        for i, (_, key) in enumerate(order):
            ranks[key, version] = i
    return {(s["operation"], s["opcode"], *(ranks[s["id"], v] for v in VERSIONS)): s["id"] for s in sites}


def classify(base, head):
    old, new = index(*base), index(*head)
    groups, matches = {}, {}
    for key, sites in new.items():
        previous = [base[1].get((key, v)) for v in VERSIONS]
        current = [head[1][key, v] for v in VERSIONS]
        left, right = positions(old.get(key, [])), positions(sites)
        if not any(previous):
            kind = "new"
        elif not all(previous):
            kind = "ambiguous"
        elif previous != current:
            kind = "modified"
        elif left.keys() != right.keys():
            kind = "ambiguous"
        else:
            kind = "unchanged"
            matches.update({right[pos]: left[pos] for pos in right})
        for site in sites:
            groups[site["id"]] = kind
    removed = sorted(s["id"] for key, sites in old.items()
                     if all((key, v) not in head[1] for v in VERSIONS) for s in sites)
    return groups, matches, removed


class Observation(NamedTuple):
    status: str
    key: str = ""
    pair: str = ""
    control: str = ""
    mutant: str = ""


def observation(profile, trial, credit):
    """Fingerprint only the public before/after pair selected by the original verifier."""
    status = trial["status"]
    if status not in STATUSES:
        raise ValueError("Invalid trial status")
    if not credit or credit["profile"] != profile:
        return Observation(status)
    if status not in CHANGES:
        raise ValueError("Missing credited trial")
    changes = trial.get("witnesses", {})
    if not isinstance(changes, dict) or not changes:
        raise ValueError("Missing credited observation")
    key = credit["witness"]
    if profile == "suite":
        if not key or suite_witness(trial) != key:
            raise ValueError("Invalid suite witness")
        key, = changes
    elif key not in PUBLIC | {"application"}:
        raise ValueError("Expected public witness")
    elif (key == "application") != (status == "value_change") or ("application" in changes) != (key == "application"):
        raise ValueError("Mislabeled public observation")
    pair = changes.get(key)
    if not isinstance(pair, list) or len(pair) != 2 or pair[0] == pair[1]:
        raise ValueError("Missing credited observation")
    return Observation(status, key, digest(pair), digest(pair[0]), digest(pair[1]))


def compare_observations(before, after, paired):
    def details(samples):
        return [dict(status=item.status, key=item.key or None, digest=item.pair or None) for item in sorted(samples)]

    if not after:
        state = "paired_pending" if paired else "no_paired_evidence"
    elif len(before) > 1 or len(after) > 1:
        state = "mixed"
    elif before == after:
        state = "reproduced"
    else:
        current, = after
        state = "changed" if current.key else "survived" if current.status == "survived" else "unconfirmed"
    result = dict(state=state, before=details(before), after=details(after))
    if state == "changed":
        original, = before
        # Comparing values from different report fields or suite probes would be misleading.
        if original.key != current.key:
            result["changed_parts"] = ["key"]
        else:
            result["changed_parts"] = [part for part in ("control", "mutant")
                                       if getattr(original, part) != getattr(current, part)]
    return result


def coverage(samples):
    # Keep contradictory reruns separate. Two one-sided controls cannot form a pair.
    if not samples:
        state = "not_measured"
    elif len(samples) > 1:
        state = "mixed"
    else:
        versions, = samples
        state = "paired" if len(versions) == len(VERSIONS) else "one_version" if versions else "no_hits"
    return dict(state=state, hits=[list(versions) for versions in sorted(samples)])


def evidence(plan, ledgers, watch=None, changed=frozenset(), dispatch=None):
    watch = watch or {}
    paired, trials, kills = defaultdict(set), defaultdict(dict), defaultdict(set)
    hits = defaultdict(lambda: defaultdict(set))
    sites = {s["id"]: s for s in plan["sites"] if s["scope"] == "body"}

    def record_hits(profiles, rows):
        if [row["id"] for row in rows] != plan["selected"]:
            raise ValueError("Replay inventory mismatch")
        for row in rows:
            key = row["id"]
            check_coverage(row, sites[key], profiles)
            # Include empty samples so a later miss cannot silently validate an earlier pair.
            watched = profiles if key in changed or key in watch else ()
            for name in watched:
                hits[key][name].add(tuple(v for v in VERSIONS if name in row["profiles"][v]))
            paired[key].update(row["paired"])

    if dispatch is not None:
        record_hits(*dispatch)
    for profiles, ledger in ledgers:
        record_hits(profiles, ledger)
        for row in ledger:
            key = row["id"]
            credit = row["credit"]
            if credit and credit["profile"] not in row["observations"]:
                raise ValueError("Missing credited trial")
            for profile, result in row["observations"].items():
                if profile not in row["paired"]:
                    raise ValueError("Unpaired trial")
                trials[key].setdefault(profile, set()).add(observation(profile, result, credit))
            # Only the independently replayed dispatcher's credit can enter the numerator.
            if credit:
                kills[key].add(credit["profile"])
    return paired, trials, kills, hits


def changed_coverage(samples, paired):
    mixed = sorted(name for name, hits in samples.items() if len(hits) > 1)
    versions = sorted({v for hits in samples.values() for hit in hits for v in hit})
    if not samples:
        state = "not_measured"
    elif paired.difference(mixed):
        state = "paired"
    elif mixed:
        state = "mixed"
    elif len(versions) == len(VERSIONS):
        state = "disjoint"
    else:
        state = "one_version" if versions else "no_hits"
    return dict(state=state, versions=versions, mixed_profiles=mixed)


def untried(row):
    if row["witnesses"]:
        return set()
    return set(row["paired"]).difference(row["coverage"]["mixed_profiles"], row["trials"])


def followups(rows):
    """List untried pairs, never combining hits from separate controls."""
    jobs = defaultdict(lambda: dict(pending=[], alternatives=[]))
    for row in rows:
        for name in untried(row):
            jobs[name]["alternatives" if row["trials"] else "pending"].append(row["id"])
    return [dict(profile=name, **jobs[name]) for name in sorted(jobs)]


class Candidate(NamedTuple):
    fallback: bool
    alternative: bool
    options: int
    site: str
    profile: str
    method: tuple


def bounded_followups(rows, profile_limit, marked_limit, related=None, scheduled=None):
    """Choose one untried pair per position. Leave the score and complete follow-up lists intact."""
    if min(profile_limit, marked_limit) < 1:
        raise ValueError("Both pilot limits must be positive")
    costs, table, unavailable = {}, [], set()
    skipped = 0
    for slot, row in enumerate(rows):
        options = untried(row)
        if scheduled is not None:
            reserved = options.intersection(scheduled[row["id"]])
            skipped += len(reserved)
            options.difference_update(reserved)
        unavailable.update(options - PROFILE_NAMES)
        options &= PROFILE_NAMES
        for name in options.difference(costs):
            costs[name] = len(VERSIONS) * passes(name)
        available = sorted(name for name in options if costs[name] <= marked_limit)
        if available:
            key = tuple(row["method"])
            earlier = (related or {}).get((key, row["operation"]), ())
            matching = [name for name in available if name in earlier]
            table.append(dict(slot=slot, source=source_locations(row), method=key[1], fallback=not matching,
                              paired=matching or available, planned=[]))
    plan_inputs(table, sorted(costs), 1)
    jobs = defaultdict(list)
    for proposal in table:
        row = rows[proposal["slot"]]
        name, = proposal["planned"]
        jobs[name].append(Candidate(proposal["fallback"], bool(row["trials"]), len(proposal["paired"]),
                                    row["id"], name, tuple(row["method"])))

    # Prefer a previous witness for the same method and operator, then method breadth per marked pass.
    selected, covered = [], set()
    for _ in range(min(len(jobs), profile_limit)):
        def priority(name):
            novel = {item.method for item in jobs[name]} - covered
            matches = {item.method for item in jobs[name] if not item.fallback} & novel
            pending = {item.method for item in jobs[name] if not item.alternative} & novel
            return (-Fraction(len(matches), costs[name]), -Fraction(len(pending), costs[name]),
                    -Fraction(len(novel), costs[name]), -Fraction(len(jobs[name]), costs[name]), name)

        name = min(jobs, key=priority)
        covered.update(item.method for item in jobs[name])
        selected.extend(jobs.pop(name))

    # Visit each method before repeating it within a tier. Break ties in favor of scarcer inputs.
    seen, order = Counter(), []
    for item in sorted(selected):
        order.append((item.fallback, seen[item.method], item.alternative, item.options, costs[item.profile], item))
        seen[item.method] += 1
    batches, methods = defaultdict(list), set()
    remaining = marked_limit
    for *_, cost, item in sorted(order):
        if cost <= remaining:
            batches[item.profile].append(item.site)
            methods.add(item.method)
            remaining -= cost
    extra = dict(scheduled_pairs_skipped=skipped) if scheduled is not None else {}
    return dict(profile_limit=profile_limit, marked_limit=marked_limit, eligible=len(table), **extra,
                unavailable_profiles=sorted(unavailable),
                selected=sum(map(len, batches.values())), methods=len(methods), marked_passes=marked_limit - remaining,
                pilots=[dict(profile=name, pilot_sites=ids) for name, ids in sorted(batches.items())])


def reruns(checks):
    """Group outstanding prior witnesses by input, including sites retained by a different input."""
    jobs = defaultdict(lambda: dict(needs_control=[], pilot_sites=[]))
    for row in checks:
        for profile, samples in row["observations"].items():
            if samples["after"] or len(samples["before"]) != 1:
                continue
            state = row["coverage"][profile]["state"]
            if state == "paired":
                jobs[profile]["pilot_sites"].append(row["head"])
            elif state == "not_measured":
                jobs[profile]["needs_control"].append(row["head"])
    return [dict(profile=name, **jobs[name]) for name in sorted(jobs)]


def recovery_inputs(checks, hits, trials):
    """Suggest untried pairs only after accounting for every earlier witness."""
    jobs = defaultdict(lambda: dict(survived=[], unconfirmed=[], lost_coverage=[]))
    for row in checks:
        if row["current"]:
            continue
        states = {sample["state"] for sample in row["observations"].values()}
        reach = {sample["state"] for sample in row["coverage"].values()}
        if (states.intersection({"mixed", "paired_pending"}) or reach.intersection({"mixed", "not_measured"})
                or any(len(sample["before"]) != 1 for sample in row["observations"].values())):
            continue
        # Preserve a failed repeat even if another old input survived or no longer reaches both targets.
        reason = "unconfirmed" if "unconfirmed" in states else "survived" if "survived" in states else "lost_coverage"
        key = row["head"]
        for name, samples in hits[key].items():
            if name not in row["previous"] and name not in trials.get(key, {}) and samples == {tuple(VERSIONS)}:
                jobs[name][reason].append(key)
    return [dict(profile=name, **jobs[name]) for name in sorted(jobs)]


def first_witnesses(matches, before_pairs, originals, prior, trials, kills):
    """Describe newly observed evidence on unchanged bodies, separate from the incremental score."""
    for key, old in sorted(matches.items()):
        if old not in before_pairs or old in prior or key not in kills:
            continue
        previous = originals.get(old, {})
        current = kills[key]
        if any(len(samples) > 1 for samples in (*previous.values(), *trials[key].values())):
            state = "mixed"
        elif not previous:
            state = "paired_pending" if before_pairs[old] else "not_paired"
        else:
            survived = {name for name, samples in previous.items() if Observation("survived") in samples}
            if survived.intersection(current):
                state = "same_profile_survived"
            else:
                state = "other_profile_survived" if survived else "unconfirmed"
        yield dict(base=old, head=key, state=state, current=sorted(current),
                   previous={name: sorted({item.status for item in samples}) for name, samples in previous.items()})


def report(base, head, before=(), after=(), *, full_campaign=False, suggest_pilots=None, dispatch=None):
    groups, matches, removed = classify(base, head)
    before_pairs, originals, prior, _ = evidence(base[0], before)
    watch = {key: prior[old] for key, old in matches.items() if old in prior}
    ids = sorted(key for key, group in groups.items() if group != "unchanged")
    paired, trials, kills, hits = evidence(head[0], after, watch, set(ids), dispatch)
    additions = list(first_witnesses(matches, before_pairs, originals, prior, trials, kills))
    sites = {s["id"]: s for s in head[0]["sites"]}
    rows = []
    for key in ids:
        site = sites[key]
        rows.append(dict(id=key, kind=groups[key], method=method(site), targets=site["targets"],
                         operation=site["operation"], paired=sorted(paired.get(key, ())),
                         coverage=changed_coverage(hits[key], paired.get(key, set())),
                         trials={p: sorted({item.status for item in outcomes})
                                 for p, outcomes in trials.get(key, {}).items()},
                         witnesses=sorted(kills.get(key, ()))))
    checks = []
    for key, old in sorted(matches.items()):
        if old not in prior:
            continue
        repeated = prior[old].intersection(trials.get(key, {}))
        if key in kills:
            state = "retained"
        elif prior[old] <= repeated:
            state = "unconfirmed_on_repeat"
        else:
            state = "needs_replay"
        observations = {
            name: compare_observations(originals[old][name], trials.get(key, {}).get(name, set()),
                                       name in paired.get(key, ()))
            for name in sorted(prior[old])
        }
        checks.append(dict(base=old, head=key, state=state, previous=sorted(prior[old]), repeated=sorted(repeated),
                           current=sorted(kills.get(key, ())), observations=observations,
                           coverage={name: coverage(hits[key][name]) for name in observations}))
    total = len(ids)
    tested = sum(key in trials for key in ids)
    credited = sum(key in kills for key in ids)
    pending = [k for k in ids if paired.get(k) and k not in trials]
    complete = total > 0 and not pending and (full_campaign or tested == total) and "ambiguous" not in groups.values()
    status = "empty" if not total else "measured" if complete else "incomplete"
    advisory = {}
    if dispatch is not None:
        advisory["schedule"] = scheduled_witnesses(checks, dispatch[1])
    if suggest_pilots:
        related = defaultdict(set)
        for site in base[0]["sites"]:
            for name in prior.get(site["id"], ()):
                if len(originals[site["id"]][name]) == 1:
                    related[method(site), site["operation"]].add(name)
        scheduled = {r["id"]: r["planned"] for r in dispatch[1]} if dispatch is not None else None
        advisory["suggestion"] = bounded_followups(rows, *suggest_pilots, related=related, scheduled=scheduled)
    return dict(purpose="incremental-method-report-advisory", base=digest(base[0]), head=digest(head[0]),
                status=status, previous_counts=Counter(item["state"] for item in checks),
                first_witness_counts=Counter(item["state"] for item in additions), first_witnesses=additions,
                observation_counts=Counter(o["state"] for row in checks for o in row["observations"].values()),
                coverage_counts=Counter(c["state"] for row in checks for c in row["coverage"].values()),
                inventory=len(groups), categories=Counter(groups.values()), removed_method_sites=removed,
                denominator=total, tested=tested, confirmed=credited, remaining=total - tested,
                paired_pending=pending, unpaired=sum(not paired[k] for k in ids) if paired else None,
                changed_coverage_counts=Counter(row["coverage"]["state"] for row in rows),
                followups=followups(rows),
                **requirements(total),
                lower_bound_percent=100 * credited / total if total and paired else None,
                score_percent=100 * credited / total if complete else None,
                previous_witnesses=checks, reruns=reruns(checks), recovery_inputs=recovery_inputs(checks, hits, trials),
                sites=rows, **advisory)


def measured_profiles(archive, bundle):
    # A profile with no hits anywhere is absent from every row of the coverage map.
    manifest = json.loads((Path(archive) / "manifest.json").read_bytes())
    if digest(manifest) != bundle:
        raise ValueError("Control manifest differs from its independent pin")
    return set(manifest["profiles"])


def main():
    parser = ArgumentParser(description=__doc__)
    for side in ("base", "head"):
        parser.add_argument("--" + side, nargs=3, metavar=("PLAN", "JAR", "PLAN_ID"), required=True)
        for kind in ("pilot", "campaign"):
            parser.add_argument("--" + side + "-" + kind, nargs=5, action="append", default=[],
                                metavar=("CHECKOUT", "ARCHIVE", "BUNDLE_ID", "RESULTS_SHA", "SUMMARY_SHA"))
    parser.add_argument("--head-controls", nargs=3, metavar=("CHECKOUT", "BUNDLE", "BUNDLE_ID"),
                        help="Replay a fresh JVM hybrid schedule for head coverage and previous witness selection. "
                             "Keeps scheduled pairs out of pilot suggestions. Supplies no trials or credit.")
    parser.add_argument("--asm", type=Path)
    parser.add_argument("--check-head-fixtures", action="store_true",
                        help="Require every head pilot to use the current profile inputs, including generated "
                             "sources, callers, libraries, application output and public diagnostics for each compiler. "
                             "Historical runs are unchanged.")
    parser.add_argument("--suggest-pilots", type=int, nargs=2, metavar=("PROFILES", "MARKED"),
                        help="Suggest untried changed sites within profile and marked K2 pass limits. "
                             "Excludes controls and uninstrumented confirmation. Advisory only.")
    parser.add_argument("--out", type=Path, required=True)
    args = parser.parse_args()
    if args.check_head_fixtures and not args.head_pilot:
        parser.error("--check-head-fixtures requires --head-pilot")
    if args.suggest_pilots and min(args.suggest_pilots) < 1:
        parser.error("--suggest-pilots requires positive limits")
    asm = args.asm or default_asm()
    base, head = load_inventory(args.base, asm), load_inventory(args.head, asm)
    pins = []

    def ledgers(side, pin):
        for kind in ("pilot", "campaign"):
            for checkout, archive, bundle, results, summary in getattr(args, side + "_" + kind):
                pins.append(dict(side=side, kind=kind, bundle=bundle, results=results, summary=summary))
                check = args.check_head_fixtures and side == "head" and kind == "pilot"
                rows = replay(pin, checkout, archive, bundle, results, summary, campaign=kind == "campaign",
                              check_fixtures=check)
                yield measured_profiles(archive, bundle), rows

    dispatch = None
    if args.head_controls:
        dispatch = load_dispatch(args.head[2], *args.head_controls)
        pins.append(dict(side="head", kind="controls", bundle=args.head_controls[2]))
    result = report(base, head, ledgers("base", args.base[2]), ledgers("head", args.head[2]),
                    full_campaign=bool(args.head_campaign), suggest_pilots=args.suggest_pilots, dispatch=dispatch)
    result["evidence"] = pins
    if args.check_head_fixtures:
        result["head_pilot_fixtures_checked"] = True
    with args.out.open("x") as stream:
        json.dump(result, stream, sort_keys=True, indent=2)
        stream.write("\n")
    summary = {k: v for k, v in result.items() if not isinstance(v, list)}
    if "schedule" in summary:
        summary["schedule"] = summary["schedule"]["counts"]
    if "suggestion" in summary:
        summary["suggestion"] = {k: v for k, v in summary["suggestion"].items() if k != "pilots"}
    print(json.dumps(summary, indent=2))


if __name__ == "__main__":
    main()
