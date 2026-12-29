"""Bind reviewed IR, JVM events and compiler decisions to the fixture's source methods."""
from collections import defaultdict
import difflib
import json
import re

from classfiles import TOOLS, Report
from decision_trace import read_trace


def source_decisions(log: str):
    positions = {}
    for source in (TOOLS / "fixtures").glob("*/*.kt"):
        method = None
        for line, text in enumerate(source.read_text().splitlines(), 1):
            match = re.match(r"fun (\w+)\(", text)
            if match:
                method = f"{source.name}:{match[1]}"
            if method:
                positions[source.name, line] = method
    result = defaultdict(list)
    for row in read_trace(log):
        site = positions.get((row.file, row.line))
        if not site:
            raise ValueError(f"Unmapped decision {row}")
        result[site].append(row.operation + " " + row.route + (" risk" if row.risk else ""))
    return dict(result)


def ir_event(line: str):
    call = re.search(r"\b(CALL|CONSTRUCTOR_CALL) '[^']*?\b(?:fun|constructor) (\S+) .*? declared in ([^']+)'", line)
    if call:
        return f"{call[1]} {call[3]}.{call[2]}"
    reference = re.search(r"\bRICH_(FUNCTION|PROPERTY)_REFERENCE .*?reflectionTarget='([^']+)'", line)
    if reference:
        target = reference[2]
        owner = target.split(" declared in ")[-1]
        name = re.search(r"\b(?:fun|constructor) (\S+)|\b(\w+): ", target)
        if not name or owner == target:
            raise ValueError(f"Invalid IR reference: {target}")
        return f"{reference[1]}_REFERENCE {owner}.{name[1] or name[2]}"
    literal = re.search(r"\bCONST (\w+) type=\S+ value=(.*)", line)
    if literal:
        return f"CONST {literal[1]} {literal[2]}"
    guard = re.search(r"\b(GET|SET)_VAR 'var (\w+):", line)
    if guard:
        return guard[1] + " var " + re.sub(r"^tmp\d+$", "tmp#", guard[2])
    argument = re.search(r"\bGET_VAR '(?:val )?(\w+):", line)
    if argument:
        return "GET " + re.sub(r"^tmp\d+$", "tmp#", argument[1])
    target = re.search(r"\bCLASS_REFERENCE 'CLASS \w+ name:(\w+) ", line)
    if target:
        return "CLASS " + target[1]
    node = re.search(r"\b(VARARG|TRY|THROW) type=", line)
    if node:
        return node[1]
    if re.search(r"\b(?:CALL|CONSTRUCTOR_CALL|RICH_\w+_REFERENCE|CLASS_REFERENCE|CONST|GET_VAR|SET_VAR)\b", line):
        raise ValueError(f"Unrecognized IR event: {line}")


def ir_fragments(dump: str, selected: set[str]):
    fragments = {}
    file, site = None, None
    for line in dump.splitlines():
        if line.startswith("  FILE "):
            file = re.split(r"[/\\]", line)[-1]
            site = None
        elif re.match(r"^    \S", line):
            fun = re.match(r"^    FUN name:(\w+) visibility:", line)
            site = f"{file}:{fun[1]}" if fun else None
            if site in selected:
                if site in fragments:
                    raise ValueError(f"Duplicate top-level IR method {site}")
                fragments[site] = []
        elif site in selected:
            event = ir_event(line)
            if event:
                fragments[site].append(event)
    if set(fragments) != selected:
        raise ValueError(f"Missing IR method(s): {selected - fragments.keys()}")
    return fragments


def jvm_sequence(report: Report, jvm_method: str):
    matched = [row for row in report.entries("METHOD") if row[0] + "." + row[1] + row[2] == jvm_method]
    if len(matched) != 1:
        raise ValueError(f"Expected exactly one {jvm_method}, got {len(matched)}")
    # Follow concrete generated callable references as well as the factory loading INSTANCE.
    # JVM bridge methods only cast arguments and delegate to these typed bodies.
    nested = [owner + "." + name + desc for owner, name, desc, flags, _ in report.entries("METHOD")
              if owner.startswith(jvm_method.split("(", 1)[0].replace(".", "$") + "$")
              and name in ("invoke", "get") and not int(flags) & 0x40]
    result = []
    for method in [jvm_method, *nested]:
        if method != jvm_method:
            result.append("BODY " + method)
        for kind, location, *args in report.rows:
            if location != method:
                continue
            if kind in ("CALL", "ACCESS"):
                opcode, owner, name, desc = args
                result.append(f"{opcode} {owner}.{name}{':' if kind == 'ACCESS' else ''}{desc}")
            elif kind in ("ALLOC", "INDY", "HANDLE", "CONTROL", "PUSH", "TYPE"):
                result.append(" ".join([kind, *args]))
    # JVM lambda ordinal suffixes are compiler-local. Preserve the enclosing operation.
    return [re.sub(r"(?<=\$)\d+(?=[.$;]|$)", "#", event) for event in result]


def compare(description, expected, actual):
    if actual != expected:
        before, after = (json.dumps(data, indent=2, sort_keys=True).splitlines() for data in (expected, actual))
        diff = difflib.unified_diff(before, after, fromfile="reviewed", tofile="actual", lineterm="")
        raise ValueError(f"{description}\n" + "\n".join(diff))


def bytecode_for(events, version: str):
    # Kotlin 2.4 materializes the nullable receiver predicate before IFNE. 2.5 jumps to the null check.
    return [step for event in events for step in (event[version] if isinstance(event, dict) else [event])]


def verify_pair_flags(dump: str):
    # The pair factory alone does not opt Target.plus into scalar dispatch after binding.
    flags = re.findall(r'ARG signature: CONST String type=kotlin\.String value="plus\(I\)I"\s+'
                       r'ARG arity: CONST Int type=kotlin\.Int value=2\s+'
                       r'ARG flags: CONST Int type=kotlin\.Int value=(-?\d+)', dump)
    if len(flags) != 1 or not int(flags[0]) & (1 << 27):  # FUNCTION_PAIR_BODY in format 42
        raise ValueError(f"Expected scalar dispatch for Target.plus, got flags {flags}")


def verify_golden(version: str, mode: str, report: Report, dump: str, log: str):
    cases = json.loads((TOOLS / "golden.json").read_text())
    verify_pair_flags(dump)
    if mode == "report":
        compare("Changed reflection decisions", {k: v["decisions"] for k, v in cases.items()}, source_decisions(log))
    selected = {k for k in cases if not k.endswith(":main") and (mode == "report" or k.startswith("Static.kt:"))}
    if not selected:
        raise ValueError(f"No {mode} goldens")
    fragments = ir_fragments(dump, selected)
    for site in sorted(selected):
        case = cases[site]
        compare(f"{site} {mode} IR", case["ir"], fragments[site])
        compare(f"{site} {mode} bytecode", bytecode_for(case["jvm"], version), jvm_sequence(report, case["method"]))
