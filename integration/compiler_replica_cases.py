"""Independent expected results for the probes used by the diagnostic audit."""
from collections import Counter
import re

from compiler_mutation.runner import SOURCES
from compiler_replica import CASES


# Epoch and result from the source fixtures. The throwing receiver must stop the
# operation after its first read even if the successful path is affected.
EXPECTED = {
    "annotation.payload": (49, f"[1025, 0, {sum(range(1025))}, 1024]"),
    "class.annotations": (10, "[7]"),
    "class.companion": (7, "true"),
    "class.data": (71, "[true, true, false]"),
    "class.dynamic": (2, "[Sample, false, false, false, false, PUBLIC]"),
    "class.literalProperties": (12, "[token, value]"),
    "class.nested": (8, "[Companion, Nested]"),
    "class.noPrimary": (65, "true"),
    "class.plainObject": (73, "[true, true]"),
    "constructor.binary": (54, "remote"),
    "constructor.call": (13, "42"),
    "constructor.defaults": (14, "17"),
    "constructor.inner": (15, "outer-value"),
    "constructor.required": (55, "missing-default"),
    "declaration.topLevel": (50, "input"),
    "index.topProperties": (61, "18"),
    "literal.ctor": (45, "8"),
    "literal.enum": (46, "[valueOf, values]"),
    "literal.jvmStatic": (47, "ALPHA"),
    "member.binary": (56, "[remote]"),
    "meta.generic": (52, "[T]"),
    "method.extension": (21, "s17"),
    "method.vararg": (26, "[6, 0]"),
    "portable.create": (59, "33"),
    "portable.subtypes": (57, "[Sample, Singleton]"),
    "property.extension": (29, "20"),
    "property.inherited": (31, "base"),
    "property.mutable": (28, "31"),
    "report.java": (39, "getValue"),
    "type.parameter": (32, "[(T, OUT)]"),
    "type.parentKinds": (80, "[true, true]"),
    "type.upperBound": (33, "true"),
}

# A chain belongs to exactly one scenario. The linkage case is a rejection control.
APPLICATION = {
    "constructor.binary": "java.lang.UnsupportedOperationException",
    "literal.ctor": "java.lang.ClassCastException",
    "constructor.defaults": "java.lang.reflect.InvocationTargetException, java.lang.IllegalArgumentException",
    "portable.create": "java.lang.NoSuchFieldError",
}
DIAGNOSTICS = {
    "08a93156e554d9cfa96c9177": "negative_count",
    "2ab15ac570f835fa64f3fe8d": "missing_positions",
    "0468ddc6130ae59a1e44015f": "rejected_class_literals",
    "0c1ec7c65140dd22c732ac6d": "report_became_error",
}
REJECTED = {"rejected_class_literals", "report_became_error"}
SUMMARY = "info: reflekt compilation report: "


def pair(name, error=None):
    epoch, value = EXPECTED[name]
    return {name + "/false": f"{epoch}|1|{error or value}", name + "/true": f"{epoch}|1|RECEIVER"}


def expected_trial(key):
    name = CASES[key]
    error = f"ERROR [{APPLICATION[name]}]" if name in APPLICATION else None
    return pair(name, error)


def check_observations(key, control, trial, isolated):
    name = CASES[key]
    expected = expected_trial(key)
    if not pair(name).items() <= control.items():
        raise ValueError(f"{name} control disagrees with its source contract")
    if trial != {**control, **expected}:
        raise ValueError(f"Unexpected result, exception chain, receiver or collateral change for {name}")
    if isolated != {"control": pair(name), "mutated": expected}:
        raise ValueError(f"Missing, extra or changed isolated observation for {name}")


def portable_errors():
    # The first two calls are lowered at their terminal operations. The
    # stand-alone catalog in the third probe is lowered at its own call.
    program = SOURCES[-1].read_text().splitlines()
    errors = []
    for operation in ("subtypesOf(Base::class)", "annotatedWith(Mark::class)", "catalogOf(Widget::class)"):
        row, = [(i, s) for i, s in enumerate(program, 1) if "catalogOf(" in s and operation in s]
        number, line = row
        if not re.search(r"catalogOf\(\w+::class(?:, \w+::class)*\)", line):
            raise ValueError("Portable fixture does not use named class literals")
        errors.append(f"integration/compiler_mutation/Program.kt:{number}:{line.index(operation) + 1}: "
                      "error: reflekt portable catalogOf requires named class literals")
    return errors


def negative_count(summary, control):
    values = dict(item.split("=") for item in summary.removeprefix(SUMMARY).split())
    routes = Counter(re.findall(r"reflekt decision \d+ \S+ (\w+) risk=", "\n".join(control)))
    standard = routes["Standard"]
    if not standard or int(values["standard"]) != standard or int(values["calls"]) != sum(routes.values()):
        raise ValueError("Unverified standard or total decision count")
    return summary.replace(f"calls={values['calls']} ", f"calls={sum(routes.values()) - 2 * standard} ").replace(
        f"standard={standard} ", f"standard={-standard} ")


def diagnostic_contract(kind, control, trial):
    # Compare complete messages, including multiplicity. Repeated unlocated
    # messages are coalesced by the CLI after their locations are removed.
    messages = [s for s in control if ": info: reflekt REPORT: " in s]
    if not messages:
        raise ValueError("No located control diagnostics")
    if kind == "rejected_class_literals":
        expected = portable_errors()
    elif kind == "report_became_error":
        expected = [s.replace(": info: reflekt REPORT:", ": error: reflekt REPORT:") for s in messages]
    elif kind == "negative_count":
        summary, = [s for s in control if s.startswith(SUMMARY)]
        changed = negative_count(summary, control)
        expected = [changed if s == summary else s for s in control]
    elif kind == "missing_positions":
        expected = []
        seen = set()
        for line in control:
            bare = re.sub(r"^.+\.kt:\d+:\d+: (info: reflekt (?:decision |REPORT: ).*)$", r"\1", line)
            if bare == line or bare not in seen:
                expected.append(bare)
            seen.add(bare)
    else:
        raise ValueError(f"Unexpected diagnostic class {kind}")
    if Counter(trial) != Counter(expected) or Counter(control) == Counter(trial):
        raise ValueError(f"Unexplained compiler output for {kind}")
    return len(messages)
