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
        if row["id"] == failure.identity:
            row["cells"][failure.axis] = cell("failed", str(failure))
            return


def same_control(identity, tag, clean, actual):
    if actual != clean:
        raise ProbeFailure(identity, "controls", f"{tag} changed {identity} from {clean} to {actual}")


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
    if not rows or rows.keys() != registry.keys():
        raise ValueError("Coverage does not match the operation registry")
    required = matrix(registry)
    for key, row in rows.items():
        if row["id"] != test_id(key) or row["cells"].keys() != set(AXES):
            raise ValueError(f"Missing test or coverage dimension for {key}")
        for axis, result in row["cells"].items():
            if result["status"] == "inapplicable" and result == required[key]["cells"][axis]:
                continue
            if result["status"] != "passed" or not result["evidence"]:
                raise ValueError(f"{row['id']} {axis} {result['status']}: {result['evidence']}")


def check_table(page, registry):
    pattern = r'<tr data-operation="([^"]+)"><td>[^<]+</td><td><code>[^<]+</code></td><td>([^<]+)</td></tr>'
    found = Counter((html.unescape(key), path.split(" · ")[0]) for key, path in re.findall(pattern, page))
    if CONTEXT not in registry:
        raise ValueError("Missing contextParameters control")
    for key, spec in registry.items():
        if found[key, spec["path"]] != 1:
            raise ValueError(f"Capability table missing or ambiguous for {key}")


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
    require_same("REPORT vs trace", expected, Counter(row[:4] for row in reasons))
    by_location = {row[:4]: row[4] for row in reasons}
    cases = {}
    for filename, lines in files.items():
        for number, key in lines.items():
            found = [r for r in records if r.file == filename and r.line == number and r.operation == key]
            if len(found) != 1:
                raise ValueError(f"{filename}:{number} expected one decision for {key}, found {len(found)}")
            d = found[0]
            why = by_location.get((d.source, d.line, d.column, unquote(d.operation.split("|")[4])))
            try:
                diagnostic_check(registry[key], d.route, d.risk, why)
            except ValueError as error:
                raise ProbeFailure(test_id(key), "diagnostic", str(error)) from error
            if key in cases:
                raise ValueError(f"Duplicate evidence for {key}")
            cases[key] = f"{filename}:{number}:{d.column} {d.route}", why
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
    if len(calls) != 2 * len(expected):
        raise ValueError("Incomplete matrix execution")
    return {name: calls[name, "false"] for name in sorted(expected)}


def bytecode_check(spec, code, original):
    api, _, owner, _, name, _, _, _, _ = spec["operation"].split("|")
    path, target = spec["path"], spec["target"]
    # Reified wrappers and Kotlin default arguments lower further in the JVM backend.
    inline = {"indexedFindAnnotations": "indexedAnnotationsOf", "indexedFindAnnotation": "indexedAnnotations",
              "indexedHasAnnotation": "indexedAnnotations"}
    if api == "DSL":
        required = ("Reflekt." + name if path == "Catalog" else
                    "Reflection.getOrCreateKotlinClass" if name == "classOf" else
                    ".preferredConstructor" if path == "Index" else
                    ".constructorFor" if name == "constructor" else ".indexedClassValue")
    elif api == "KOTLIN" and name == "typeOf":
        if "Reflection.typeOf:" not in original or "Reflection.typeOf:" not in code:
            raise ValueError(f"Missing reified type token for {spec['operation']}")
        return
    elif target[0].islower():
        required = "." + inline.get(target, target)
    elif api == "KOTLIN" and path in ("Index", "Literal or index"):
        if owner == "kotlin.reflect.KFunction":
            required = ".indexedFunction"
        elif owner == "kotlin.reflect.KCallable":
            required = ".indexedCallable"
        else:
            required = ".indexedClass"
    else:
        # The adapter's own interface implements this method. Its JVM descriptor must survive.
        prefix = "kotlinx/reflect/lite/" if api == "LITE" else "kotlin/reflect/"
        expected = [s for s in re.findall(r"(?:Interface)?Method (\S+)", original) if s.startswith(prefix)]
        names = {name, "get" + name[0].upper() + name[1:]}
        calls = [call for call in expected if call.split(":")[0].split(".")[-1] in names]
        if not calls or not all(call in code for call in calls):
            raise ValueError(f"Adapter invocation missing for {spec['operation']}")
        return
    if required not in code or (target[0].islower() and "io/heapy/reflekt/" not in code):
        raise ValueError(f"{spec['operation']} missing bytecode for {required}")
