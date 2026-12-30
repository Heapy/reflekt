"""Evidence required for each operation. Only platform calls lack executable indexed behavior."""
from collections import Counter
import html
import re
from urllib.parse import unquote

from decision_trace import read_trace
from mode_diagnostics import diagnostics, require_same
from operation_examples import test_id

AXES = ("recognition", "diagnostic", "positive", "negative", "differential", "bytecode", "incremental", "adapter", "controls")
CONTEXT = "KOTLIN|kotlin.reflect.full|kotlin.reflect.KCallable|GET|contextParameters|0||kotlin.collections.List|false"


class ProbeFailure(ValueError):
    def __init__(self, identity, axis, detail):
        self.identity, self.axis = identity, axis
        super().__init__(detail)


def mark_failed(rows, failure):
    for row in rows.values():
        if row["id"] == failure.identity or row["operation"].split("|")[0] == failure.identity:
            row["cells"][failure.axis] = cell("failed", str(failure))


def same_control(identity, tag, clean, actual):
    if actual != clean:
        raise ProbeFailure(identity, "controls", f"{tag} changed {identity} from {clean} to {actual}")


def compare_sample(row, tag, actual, expected):
    name, cells = row["id"], row["cells"]
    module = row["operation"].split("|")[0].lower()
    if actual.startswith("ERROR ") or actual != expected:
        details = f"{tag} {name} expected {expected}, found {actual}"
        cells["positive"] = cell("failed", details)
        if module != "dsl":
            cells["differential"] = cell("failed", details)
        raise ValueError(details)
    if row["operation"] == CONTEXT and actual != "[label]":
        raise ProbeFailure(name, "positive", f"Expected a named context parameter, got {actual}")
    cells["positive"] = cell("passed", f"{tag}-{module}.txt {actual}")
    if module != "dsl":
        cells["differential"] = cell("passed", f"{tag}-{module}Original.txt {expected}")


def cell(status, evidence):
    if status not in {"passed", "failed", "missing", "inapplicable"} or not evidence:
        raise ValueError(f"Unknown status or missing evidence for {status}")
    return {"status": status, "evidence": evidence}


def matrix(registry):
    rows = {}
    for key, spec in registry.items():
        cells = {axis: cell("missing", "No result") for axis in AXES}
        if spec["path"] == "Platform":
            for axis in ("positive", "differential", "adapter"):
                cells[axis] = cell("inapplicable", "Platform operation has no indexed implementation")
        elif key.startswith("DSL|"):
            cells["differential"] = cell("inapplicable", "Reflekt-only query with an explicit expected value")
        rows[key] = {"id": test_id(key), **spec, "cells": cells}
    return rows


def no_gaps(rows, registry):
    if not rows or rows.keys() != registry.keys() or len({row["id"] for row in rows.values()}) != len(rows):
        raise ValueError("Coverage does not match the operation registry")
    required = matrix(registry)
    for key, row in rows.items():
        if row["id"] != test_id(key) or row["cells"].keys() != set(AXES):
            raise ValueError(f"Missing test or coverage dimension for {key}")
        if any(row.get(field) != value for field, value in registry[key].items()):
            raise ValueError(f"Different operation metadata for {key}")
        for axis, result in row["cells"].items():
            wanted = required[key]["cells"][axis]
            if wanted["status"] == "inapplicable":
                if result != wanted:
                    raise ValueError(f"Changed applicability of {key} {axis}")
            elif result["status"] != "passed" or not result["evidence"]:
                raise ValueError(f"{row['id']} {axis} {result['status']}: {result['evidence']}")


def visible_signature(key):
    # Derive the public label independently from the canonical operation identifier.
    api, container, receiver, form, name, generic, args, _, suspend = map(unquote, key.split("|"))

    def short(type_name):
        if type_name.startswith(("kotlin.reflect.K", "kotlinx.reflect.lite.K")):
            return type_name.split("reflect.")[-1].removeprefix("lite.")
        return {"kotlin.Array...": "vararg Any?", "*": "T"}.get(type_name, type_name.rsplit(".", 1)[-1])

    title = "suspend " if suspend == "true" else ""
    if form == "SET":
        title += "set "
    title += (short(receiver) + "." if receiver else "") + name
    if int(generic):
        title += "<" + ", ".join(["T"] + ["F"] * (int(generic) - 1)) + ">"
    if form != "GET":
        title += "(" + ", ".join(map(short, args.split(","))) + ")"
    if container == "kotlin.reflect":
        title += " · stdlib"
    return {"KOTLIN": "Kotlin", "LITE": "Lite", "DSL": "Reflekt", "JAVA": "Java"}[api], title


def check_table(page, registry, *later):
    pattern = r'<tr data-operation="([^"]+)"><td>([^<]+)</td><td><code>([^<]+)</code></td><td>([^<]+)</td></tr>'
    found = Counter(tuple(map(html.unescape, row)) for row in re.findall(pattern, page))
    expected = {}
    for version in (registry, *later):
        if CONTEXT not in version or not expected.keys() <= version.keys():
            raise ValueError("Missing contextParameters control or earlier signature")
        for key, spec in version.items():
            if key in expected:
                if expected[key][0] != spec["path"]:
                    raise ValueError(f"Conflicting paths for {key}")
                continue
            since = "" if version is registry else " · Kotlin " + spec["kotlin"].rsplit(".", 1)[0] + "+"
            expected[key] = spec["path"], since
    wanted = Counter((key, *visible_signature(key), path + since) for key, (path, since) in expected.items())
    if found != wanted or page.count("data-operation=") != len(wanted):
        raise ValueError(f"Capability table mismatch: missing {wanted - found}, unexpected {found - wanted}")


def diagnostic_check(spec, route, risk, reason):
    if spec["path"] == "Platform":
        if route != "Unsupported" or not risk or reason != "unsupported operation requires JVM reflection":
            raise ValueError(f"Expected unsupported diagnostic for {spec['operation']}")
        return
    expected = "Standard" if spec["path"] in ("Standard API", "Literal or standard API") else "Indexed"
    if route != expected or risk != bool(reason):
        raise ValueError(f"Unexpected {route} or diagnostic {reason!r} for {spec['operation']}")
    if spec["operation"] == CONTEXT and reason != "indexed operation may require JVM fallback":
        raise ValueError("contextParameters control lost its fallback diagnostic")


def verify_report(log, files, registry, *, incremental=False):
    # The first IC iteration compiles Edit.kt (no operations), the second its dependents.
    records = read_trace(log, source_modules=files, empty_compilations=len(files) if incremental else 0)
    reasons = diagnostics(log, "REPORT")
    expected = Counter((d.source, d.line, d.column, unquote(d.operation.split("|")[4])) for d in records if d.risk)
    by_location = {row[:4]: row[4] for row in reasons}
    cases = {}
    for filename, lines in files.items():
        for number, key in lines.items():
            found = [r for r in records if r.file == filename and r.line == number and r.operation == key]
            if len(found) != 1:
                raise ProbeFailure(test_id(key), "recognition",
                                   f"{filename}:{number} expected one decision for {key}, found {len(found)}")
            d = found[0]
            why = by_location.get((d.source, d.line, d.column, unquote(d.operation.split("|")[4])))
            try:
                diagnostic_check(registry[key], d.route, d.risk, why)
            except ValueError as error:
                raise ProbeFailure(test_id(key), "diagnostic", str(error)) from error
            if key in cases:
                raise ValueError(f"Duplicate evidence for {key}")
            cases[key] = f"{filename}:{number}:{d.column} {d.route}", why
    require_same("REPORT vs trace", expected, Counter(row[:4] for row in reasons))
    if cases.keys() != registry.keys():
        raise ValueError("Missing decision for an operation")
    return cases


def observations(log, epoch, expected):
    calls = {}
    for line in log.splitlines():
        if not line.startswith("sample|"):
            continue
        _, name, negative, value, count, result = line.split("|", 5)
        axis = "negative" if negative == "true" else "positive"
        if name not in expected or value != str(epoch) or count != "1":
            raise ProbeFailure(name, axis, f"Unexpected operation or evaluation count in {line}")
        if negative not in ("true", "false") or (name, negative) in calls:
            raise ProbeFailure(name, axis, f"Duplicate or invalid execution in {line}")
        if negative == "true" and result != "RECEIVER":
            raise ProbeFailure(name, axis, f"Lost throwing receiver in {line}")
        calls[name, negative] = result
    for name in sorted(expected):
        for flag, axis in (("false", "positive"), ("true", "negative")):
            if (name, flag) not in calls:
                raise ProbeFailure(name, axis, f"Missing {axis} execution for {name}")
    return {name: calls[name, "false"] for name in sorted(expected)}


# Only actual javap instructions count. A name in a string constant or on another owner proves nothing.
INVOKE = re.compile(r"(?m)^[ \t]*\d+:\s+invoke(?:static|interface|virtual|special)\s+#\d+(?:,\s*\d+)?\s+"
                    r"// (?:Interface)?Method ([\w/$]+)\.([^:\s]+):(\S+)")


def class_selector(spec, code):
    modifier = int(spec["modifier"])
    if modifier:
        value = f"iconst_{modifier}" if modifier <= 5 else rf"[bs]ipush\s+{modifier}"
        helper = "indexedClassFlag"
    else:
        selector = "io/heapy/reflekt/model/ClassOperation"
        value = rf"getstatic\s+#\d+\s+// Field {selector}\.{re.escape(spec['target'])}:L{selector};"
        helper = "indexedClassValue"
    following = rf"\s+\d+:\s+invokestatic\s+#\d+\s+// Method io/heapy/reflekt/runtime/ClassOperationsKt\.{helper}:"
    if not re.search(rf"(?m)^\s*\d+:\s+{value}{following}", code):
        raise ValueError(f"{spec['operation']} missing {spec['target']} selector for {helper}")


def bytecode_check(spec, code, original):
    api, _, owner, form, name, _, _, _, _ = spec["operation"].split("|")
    path, target = spec["path"], spec["target"]
    calls, before = INVOKE.findall(code), INVOKE.findall(original)
    if api == "KOTLIN" and name == "typeOf":
        tokens = [c for c in before if c[:2] == ("kotlin/jvm/internal/Reflection", "typeOf")]
        if not tokens or any(c not in calls for c in tokens):
            raise ValueError(f"Missing reified type token for {spec['operation']}")
        return

    prefix = "kotlinx/reflect/lite/" if api == "LITE" else "kotlin/reflect/"
    names = {name, "get" + name[0].upper() + name[1:]}
    if form == "SET":
        names = {"set" + name.removeprefix("is")}
    # Inline annotations and JVM mappings call different accessors in the unmodified program.
    alias = {"litePackage": "getLiteKPackage", "liteClass": "getLiteKClass", "liteJava": "getJavaClass",
             "indexedFindAnnotation": "getAnnotations", "indexedHasAnnotation": "getAnnotations"}
    if target in alias:
        names.add(alias[target])
    source = [c for c in before if c[0].startswith(prefix) and c[1].removesuffix("$default") in names]
    if api != "DSL" and not source:
        raise ValueError(f"Missing reference invocation for {spec['operation']}")

    # Reified wrappers and Kotlin default arguments lower further in the JVM backend.
    inline = {"indexedFindAnnotations": "indexedAnnotationsOf", "indexedFindAnnotation": "indexedAnnotations",
              "indexedHasAnnotation": "indexedAnnotations"}
    if api == "DSL":
        if path == "Catalog":
            required = "io/heapy/reflekt/Reflekt", name
        elif name == "classOf":
            required = "kotlin/jvm/internal/Reflection", "getOrCreateKotlinClass"
        elif path == "Index" or name == "constructor":
            required = "io/heapy/reflekt/ReflektKt", "preferredConstructor" if path == "Index" else "constructorFor"
        else:
            return class_selector(spec, code)
        if not any(call[:2] == required for call in calls):
            raise ValueError(f"{spec['operation']} missing bytecode for {required}")
        return

    indexed = api == "KOTLIN" and path in ("Index", "Literal or index")
    callable_helpers = {"kotlin.reflect.KFunction": "indexedFunction", "kotlin.reflect.KCallable": "indexedCallable"}
    # Callable adapters keep the original interface call on the converted receiver.
    preserve = not target[0].islower() and (not indexed or owner in callable_helpers)
    for call in source:
        if calls.count(call) != (source.count(call) if preserve else 0):
            raise ValueError(f"Wrong original invocation retention for {spec['operation']}")
    if target[0].islower():
        helper = inline.get(target, target)
    elif not indexed:
        return
    elif owner in callable_helpers:
        helper = callable_helpers[owner]
    else:
        return class_selector(spec, code)
    if not any(host.startswith("io/heapy/reflekt/") and method.removesuffix("$default") == helper
               for host, method, _ in calls):
        raise ValueError(f"{spec['operation']} missing bytecode for {helper}")
