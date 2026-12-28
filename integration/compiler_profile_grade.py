"""Conservative scoring of freshly replayed, paired application and public REPORT differences."""
from collections import Counter
import re

from compiler_mutation.evidence import JAVA, changed_cause
from compiler_mutation.plan import VERSIONS, digest
from compiler_profile_diagnostics import observations
from compiler_profile_inputs import PROFILE_NAMES, PROFILES

CHANGES = {"value_change", "diagnostic_change"}
BLOCKING = {"timed_out", "harness_error", "unstable"}
STATUSES = CHANGES | BLOCKING | {
    "survived", "compiler_error", "application_error", "report_error", "version_disagreement",
}
PUBLIC = {"REPORT.enums", "REPORT.dispatch", "REPORT.compound", "REPORT.fallback", "REPORT.calls", "REPORT.portable"}
REQUIRED = PROFILES.keys() - {"js"}


def exceptional(name, before, after):
    """Some fixtures deliberately catch API failures. A new exception must never buy a point."""
    if re.search(r"\bERROR \[|\b\w+(Exception|Error)\b", after):
        return True
    pairs = list(zip(before.split("|"), after.split("|"), strict=True))
    if name == "abstract" and pairs[1][0] != pairs[1][1]:
        return True  # A list of normalized exception kinds.
    if name == "compound" and pairs[-1][1] not in ("empty", "unexpected"):
        return True  # A changed target exception message.
    return any(a != b and b in {"rejected", "ambiguous", "no match"} for a, b in pairs)


def suite_witness(trial):
    changes = trial["witnesses"]
    if len(changes) != 1:
        raise ValueError("A multi-probe change needs exactly one shared witness")
    key, (before, after) = next(iter(changes.items()))
    if before == after:
        raise ValueError("Identical multi-probe observations")
    if trial["status"] == "value_change":
        if (not re.fullmatch(r"[a-zA-Z0-9_.]+/(true|false)", key)
                or any(not re.fullmatch(r"\d+\|\d+\|(?!ERROR ).+", value) for value in (before, after))):
            raise ValueError("Unexpected multi-probe value")
        return None if changed_cause(key, before, after) else "application"
    if key == "REPORT.java" and before == JAVA and isinstance(after, list):
        return key
    if key == "REPORT.supportedCoverage" and before == "consistent" and isinstance(after, dict):
        if after.keys() == {"expected", "actual"} and after["expected"] != after["actual"]:
            return key
    raise ValueError("Unknown multi-probe diagnostic")


def witness(profile, trial):
    """Only call after raw replay and agreement of both fresh, uninstrumented repeats."""
    status = trial["status"]
    if status not in STATUSES:
        raise ValueError(f"Unknown profile outcome {status}")
    if status not in CHANGES:
        return None
    if profile == "suite":
        return suite_witness(trial)
    expected = {"application": PROFILES[profile][-1], **observations(profile)}
    changes = trial["witnesses"]
    if not changes or ("application" in changes) != (status == "value_change"):
        raise ValueError("Missing or mislabeled changed observations")
    for key, (before, after) in changes.items():
        if (key not in expected or digest(expected[key]) != digest(before) or before == after
                or type(after) is not type(before)):
            raise ValueError(f"Unexpected {key} evidence on {profile}")
        if key == "application":
            if (before.partition("|")[0] != after.partition("|")[0] or not all(after.split("|"))
                    or len(after.splitlines()) != 1 or before.count("|") != after.count("|")):
                raise ValueError("Invalid application observation")
        elif key == "REPORT.portable" and after != []:
            raise ValueError("Incomplete portable lookup evidence")
        elif isinstance(after, list) and any(type(item) is not str or not item for item in after):
            raise ValueError("Malformed diagnostic entries")
    if "application" in changes:
        return None if exceptional(profile, *changes["application"]) else "application"
    # Encoded decision names belong to an opt-in debugging trace. They are never public REPORT proof.
    return next(iter(sorted(PUBLIC & changes.keys())), None)


def executed(row, attempts):
    """A later profile may be skipped only after a reproduced external difference in the planned prefix."""
    planned = row["planned"]
    if len(set(planned)) != len(planned) or not set(planned) <= set(row["paired"]):
        raise ValueError("Duplicate or unreachable profile")
    for n, profile in enumerate(planned, 1):
        if profile not in attempts:
            raise ValueError(f"Missing scheduled profile {profile}")
        key = witness(profile, attempts[profile])
        if key:
            if len(attempts) != n:
                raise ValueError("Unexpected trial after a confirmed change")
            return profile, key
    if len(attempts) != len(planned):
        raise ValueError("Unexpected profile result")
    return None


def current(plan, table, results, profiles, *, pilot=False):
    """Every current body is in the denominator. No archived row contributes evidence."""
    ids = plan["selected"]
    if (plan["population"] != "full" or plan["versions"] != list(VERSIONS) or not ids
            or sorted({*ids}) != ids or ids != sorted(s["id"] for s in plan["sites"] if s["scope"] == "body")
            or ids != [row["id"] for row in table] or set(ids) != results.keys()
            or len(set(profiles)) != len(profiles) or not set(profiles) <= PROFILE_NAMES):
        raise ValueError("Current score requires a complete, unique compiler population")
    credits, blocking, by_profile = Counter(), Counter(), Counter()
    skipped = uncovered = deferred = exhausted = 0
    for row in table:
        paired = set(row["paired"])
        if (not paired <= set(profiles) or paired != set.intersection(*(set(row["profiles"][v]) for v in VERSIONS))):
            raise ValueError("Profile coverage does not match the two K2 controls")
        trials = results[row["id"]]
        unresolved = [t["status"] for t in trials.values() if t["status"] in BLOCKING]
        blocking.update(unresolved)
        proof = executed(row, trials)
        if proof:
            name, key = proof
            credits[key] += 1
            by_profile[name] += 1
        elif paired and paired == trials.keys() and not unresolved:
            # A replay can still prove a change even if the last available input was attempted.
            exhausted += 1
        skipped += len(row["planned"]) - len(trials)
        uncovered += not paired
        deferred += bool(paired) and not trials
    killed, minimum = credits.total(), (85 * len(ids) + 99) // 100
    eligible = not pilot and not deferred and REQUIRED.issubset(profiles)
    return dict(denominator=len(ids), minimum=minimum, killed=killed, uncredited=len(ids) - killed,
                more_needed=max(0, minimum - killed), exhausted=exhausted,
                possible_with_remaining_inputs=len(ids) - uncovered - exhausted,
                credits=dict(credits), by_profile=dict(by_profile), uncovered=uncovered, deferred=deferred,
                skipped_after_proof=skipped, blocking=dict(blocking), missing_profiles=sorted(REQUIRED - set(profiles)),
                eligible=eligible, passed=eligible and not blocking and killed >= minimum)
