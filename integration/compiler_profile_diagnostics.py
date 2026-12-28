"""Compare public diagnostics with the source operations and the opt-in decision trace."""
from collections import Counter
import re
from urllib.parse import unquote

from compiler_profile_inputs import FIXTURES, units
from decision_trace import read_trace
from mode_diagnostics import diagnostics


WARNINGS = {
    "outer-local": ["20:25 callBy", "20:43 parameters"],
    "reified": ["24:51 typeParameters", "25:36 declaredMemberFunctions", "26:26 typeParameters",
                "31:62 parameters", "31:88 call", "32:18 parameters", "32:43 call", "declaredMemberExtensionProperties"],
    "java-owners": ["18:29 call", "19:41 call"],
    "restricted": ["40:39 declaredMemberExtensionProperties", "41:33 declaredMemberExtensionProperties",
                   "42:39 declaredMemberExtensionProperties", "44:35 primaryConstructor", "45:33 primaryConstructor",
                   "allSupertypes", "memberProperties", "visibility"],
    "binary-slots": ["11:22 members"],
    "links": ["memberProperties", "members"],
    "abstract": ["createInstance", "isAbstract", "isCompanion", "isData", "isFinal", "isFun", "isInner", "isOpen",
                 "isSealed", "isValue"],
    "private-table": ["13:31 members", "6:59 visibility", "7:52 visibility", "companionObject", "constructors",
                      "createInstance", "declaredMemberExtensionFunctions", "declaredMemberExtensionProperties",
                      "declaredMemberProperties", "nestedClasses", "primaryConstructor"],
    "creation-full": [], "lite-shadow": [],
    "hidden": ["declaredMemberFunctions"], "inherited": ["memberProperties"], "lite": [],
    "related": ["call"], "related-indexed": ["call"],
}
# Multiple identical operations can have different risk. Pin their warning-free calls too.
SAFE_SITES = {
    "outer-local": ["19:41 members", "19:61 name"],
    "reified": ["29:31 declaredMemberFunctions", "30:44 declaredMemberFunctions"],
    "java-owners": ["17:33 memberFunctions", "20:33 superclasses", "21:34 allSupertypes", "23:40 createInstance"],
    "lite-shadow": ["15:37 kotlin", "15:44 isFinal"],
    "binary-slots": ["7:29 annotations", "9:30 members"],
    "private-table": ["14:32 members"],
    "creation-full": ["16:44 createInstance", "17:46 createInstance", "18:40 createInstance", "19:43 createInstance"],
}
# The inner class is indexed locally. Invoking a selected KCallable remains dynamic.
INNER_SITES = {
    (19, 41): ("KClass", "GET|members|0||kotlin.collections.Collection"),
    (19, 61): ("KCallable", "GET|name|0||kotlin.String"),
    (20, 25): ("KCallable", "FUNCTION|callBy|0|kotlin.collections.Map|*"),
    (20, 43): ("KCallable", "GET|parameters|0||kotlin.collections.List"),
}
UNSUPPORTED = {
    "enums": ("REPORT.enums", []),
    "foreign": ("REPORT.enums", ["pigment"]),
    "dispatch": ("REPORT.dispatch", ["17:28 invoke"]),
}
# The two invoke calls have different dispatch rules despite identical source tokens.
LITE = "kotlinx.reflect.lite"
ACTION = LITE + ".KAction"
DISPATCH = {
    (16, 27): (ACTION, "invoke", "", "kotlin.Int"),
    (17, 28): (LITE, "invoke", "kotlin.Int", "kotlin.Int"),
    (18, 25): (LITE, "bonus", "", "kotlin.Int"),
    (19, 23): (ACTION, "equals", "kotlin.Any", "kotlin.Boolean"),
    (20, 23): (ACTION, "hashCode", "", "kotlin.Int"),
    (21, 24): (ACTION, "toString", "", "kotlin.String"),
}
COMPOUND = ["12:5 uses get", "12:5 uses set", "13:19 uses get", "13:19 uses get #2", "13:19 uses set",
            "16:29 getDeclaredMethod", "18:24 invoke", "20:16 invoke"]
WIRE = ["%7C", "%25", "%2C", "été"]


def wire(log):
    # All four public messages and the final total must survive before a missing trace is evidence.
    expected = "calls=4 constants=0 direct=0 standard=0 indexed=0 fallback=0 unsupported=4 supportedCoverage=0.0%"
    summaries = [line for line in log.splitlines() if "compilation report:" in line]
    if summaries != ["i: Reflekt compilation report: " + expected]:
        raise ValueError("Missing or unexpected diagnostic summary")
    messages = diagnostics(log, "REPORT")
    if [(op, reason) for _, _, _, op, reason in messages] != [
            (unquote(name), "unsupported operation requires JVM reflection") for name in WIRE]:
        raise ValueError("Incomplete unsupported-operation diagnostics")
    owner = "kotlinx.reflect.lite.foreign.Foreign"
    decisions = [line for line in log.splitlines() if "Reflekt decision " in line]
    if not decisions:
        return []
    names = []
    for ordinal, (line, message) in enumerate(zip(decisions, messages, strict=True), 1):
        path, row, col, _, _ = message
        prefix = f"i: {path}:{row}:{col} Reflekt decision {ordinal} LITE|{owner}|{owner}|FUNCTION|"
        suffix = "|0||kotlin.Int|false Unsupported risk=true"
        if not (line.startswith(prefix) and line.endswith(suffix)):
            raise ValueError("Unexpected trace operation or location")
        names.append(line[len(prefix):-len(suffix)])
    return names


def source_decisions(log, profile):
    filename = units(profile)[-1] + ".kt"
    source = (FIXTURES / filename).read_text().splitlines()
    rows = read_trace(log)
    seen = set()
    for row in rows:
        if row.file != filename or not 1 <= row.line <= len(source) or row.column < 2:
            raise ValueError("Unexpected decision source or position")
        line = source[row.line - 1]
        token = re.match(r"\.(\w+)", line[row.column - 2:])
        if line.lstrip().startswith("import ") or not token or token[1] != row.operation.split("|")[4]:
            raise ValueError("Decision must point at the named call")
        if (row.line, row.column) in seen:
            raise ValueError("Duplicate decision for a single call")
        seen.add((row.line, row.column))
    return rows


def risks(log, profile):
    rows = source_decisions(log, profile)
    if profile == "outer-local":
        actual = {(row.line, row.column): row.operation for row in rows}
        if actual != {site: f"KOTLIN|kotlin.reflect.{owner}|kotlin.reflect.{owner}|{signature}|false"
                      for site, (owner, signature) in INNER_SITES.items()}:
            raise ValueError("Unexpected inner-class operation or signature")
    expected = Counter([*WARNINGS[profile], *SAFE_SITES.get(profile, ())])
    repeated = {label.split()[1] for label in expected if " " in label}

    def label(line, column, operation):
        return f"{line}:{column} {operation}" if operation in repeated else operation

    # A missing warning is evidence only if the corresponding operation was still analyzed.
    if expected - Counter(label(row.line, row.column, row.operation.split("|")[4]) for row in rows):
        raise ValueError("Missing decision for a checked fallback site")
    if any(row.risk and row.route != "Indexed" for row in rows):
        raise ValueError("Only indexed decisions may report possible JVM fallback")
    messages = diagnostics(log, "REPORT") if "Reflekt REPORT:" in log else []
    sites = Counter((d.source, d.line, d.column, d.operation.split("|")[4]) for d in rows if d.risk)
    if sites != Counter(m[:4] for m in messages) or any(
            m[4] != "indexed operation may require JVM fallback" for m in messages):
        raise ValueError("Fallback warnings and named source decisions disagree")
    return sorted(label(m[1], m[2], m[3]) for m in messages)


def unsupported_warnings(log, profile="enums"):
    rows = source_decisions(log, profile)
    messages = diagnostics(log, "REPORT") if "Reflekt REPORT:" in log else []
    sites = set()
    anchors = 0
    for row in rows:
        api, owner, _, _, name, *_ = row.operation.split("|")
        if (api == "KOTLIN" and owner == "kotlin.reflect.KClass" and name == "isFinal"
                and not row.risk and row.route == "Constant"):
            anchors += 1
            continue
        if profile == "dispatch":
            signature = DISPATCH.get((row.line, row.column))
            expected = signature is not None and row.operation == "|".join((
                "LITE", signature[0], ACTION, "FUNCTION", signature[1], "0", *signature[2:], "false",
            ))
        elif profile == "foreign":
            expected = api == "LITE" and owner == "kotlinx.reflect.lite.foreign.Shade" and name == "pigment"
        else:
            expected = (api == "KOTLIN" and owner in {
                "kotlin.reflect.KVisibility", "kotlin.reflect.KVariance", "kotlin.reflect.KParameter.Kind",
            } and name in {"ordinal", "name", "entries", "values", "valueOf", "compareTo"})
        if not expected or not row.risk or row.route != "Unsupported":
            raise ValueError("Unexpected unsupported decision")
        sites.add((row.source, row.line, row.column, name, "unsupported operation requires JVM reflection"))
    if anchors != 1 or len(rows) != len(sites) + 1 or Counter(messages) != Counter(sites):
        raise ValueError("Unsupported diagnostic and decision sites disagree")
    if profile == "foreign":
        return sorted(m[3] for m in messages)
    return sorted(f"{row}:{col} {name}" for _, row, col, name, _ in messages)


def link_sites():
    # The fixture contains one fused predicate. Check the user-written operations independently of the trace.
    calls = set("constructor classOf objectInstance allSuperclasses allSupertypes simpleName classifier "
                "arguments type memberProperties members name safeCast isInstance".split())
    source = (FIXTURES / "Links.kt").read_text().splitlines()
    return {(line, match.start(1) + 1, match[1]) for line, text in enumerate(source, 1)
            if not text.startswith("import ") for match in re.finditer(r"\.(\w+)", text) if match[1] in calls}


def link_call_count(log):
    # read_trace requires a complete, arithmetically consistent public report before any count is observable.
    rows = source_decisions(log, "links")
    actual = {(row.line, row.column, row.operation.split("|")[4]) for row in rows}
    expected = link_sites()
    consumed = (33, 55, "name")
    if consumed not in expected or actual not in (expected, expected - {consumed}):
        raise ValueError("A call outside the fused predicate changed")
    for row in rows:
        if row.operation.split("|")[4] == "name" and (
                row.operation != "KOTLIN|kotlin.reflect.KCallable|kotlin.reflect.KCallable|GET|name|0||kotlin.String|false"
                or row.route != "Standard" or row.risk):
            raise ValueError("Unexpected callable name operation")
    return len(rows)


def compound_warnings(log):
    # Consuming ++uses requires a second getter. A discarded uses++ requires only the read and write.
    operations = {(12, 5): ["get", "set"], (13, 19): ["get", "set", "get #2"]}
    lookup = ("java.lang.Class", "getDeclaredMethod")
    invoke = ("java.lang.reflect.Method", "invoke")
    methods = {(16, 29): lookup, (18, 24): invoke, (20, 16): invoke,
               (23, 17): ("java.lang.reflect.InvocationTargetException", "getTargetException")}
    counts = Counter()
    sites, labels = [], []
    anchor = 0
    for row in read_trace(log):
        site = (row.line, row.column)
        api, owner, _, form, name, *_ = row.operation.split("|")
        if row.file != "Compound.kt":
            raise ValueError("Unexpected compound source")
        if site == (15, 29) and name == "isFinal" and row.route == "Constant" and not row.risk:
            anchor += 1
            continue
        if not row.risk or row.route != "Unsupported":
            raise ValueError("Unexpected compound decision")
        label = ""
        if site in operations and api == "LITE" and owner == LITE + ".foreign" and name == "uses":
            if counts[site] >= len(operations[site]):
                raise ValueError("Repeated compound operation")
            label = operations[site][counts[site]]
            if form != label.split()[0].upper():
                raise ValueError("Wrong compound accessor")
        elif api != "JAVA" or form != "FUNCTION" or methods.get(site) != (owner, name) or counts[site]:
            raise ValueError("Wrong JVM call")
        counts[site] += 1
        reason = "unsupported operation requires JVM reflection" + (", " + label if label else "")
        sites.append((row.source, *site, name, reason))
        labels.append(f"{row.line}:{row.column} {name}" + (" " + label if label else ""))
    messages = diagnostics(log, "REPORT") if "Reflekt REPORT:" in log else []
    if (anchor != 1 or Counter(messages) != Counter(sites) or
            any(counts[s] not in (0, len(forms)) for s, forms in operations.items())):
        raise ValueError("Missing or repeated compound diagnostic")
    return sorted(labels)


def observations(name, log=None):
    """With no log, return the fixture contract. Every supplied log must pass independent checks."""
    values = {}
    if name in UNSUPPORTED:
        key, expected = UNSUPPORTED[name]
        values[key] = expected if log is None else unsupported_warnings(log, name)
    if name in WARNINGS:
        values["REPORT.fallback"] = WARNINGS[name] if log is None else risks(log, name)
    if name == "links":
        values["REPORT.calls"] = len(link_sites()) if log is None else link_call_count(log)
    if name == "compound":
        values["REPORT.compound"] = COMPOUND if log is None else compound_warnings(log)
    if name == "diagnostics":
        values["REPORT.encodedNames"] = WIRE if log is None else wire(log)
    return values
