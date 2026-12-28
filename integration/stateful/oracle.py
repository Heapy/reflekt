"""Check the compiler's own invalidation evidence as well as application semantics and outputs."""
from collections import Counter
from dataclasses import dataclass
from difflib import unified_diff
from hashlib import sha256
from itertools import zip_longest
import json
from pathlib import Path
import re
from zipfile import ZipFile

from replay import compilation_failures, require_compilation

SERVICE = "META-INF/services/io.heapy.reflekt.index.ReflektIndex"
PROVIDER = re.compile(r"/ReflektIndex_[0-9a-f]{24}\.class$")
AMBIGUOUS = ("e: app/src/main/kotlin/Construction.kt:5:27 Reflekt requires one public constructor "
             "with no required parameters for Model")


def dependency_errors(kotlin):
    candidate = ("Candidate 'fun <T : Any> KClass<T>.createInstance(): T' is inapplicable because of "
                 "a receiver type mismatch.")
    if kotlin == "2.5.0":
        candidate += " Actual receiver type is 'KClass<??? (Unresolved name: Extension)>'."
    return ["e: app/src/main/kotlin/External.kt:" + message for message in (
        "3:8 Unresolved reference 'external'.",
        "6:18 Unresolved reference 'Extension'.",
        "6:35 Cannot infer type for type parameter 'T'. Specify it explicitly.",
        "6:35 " + candidate,
        "6:52 Unresolved reference 'token'.",
    )]


def render(value):
    return json.dumps(value, sort_keys=True, indent=2, ensure_ascii=False) + "\n"


class Difference(AssertionError):
    def __init__(self, check, expected, actual):
        self.check, self.expected, self.actual = check, render(expected), render(actual)
        # Ignore matching entries that disappear when a history is shortened.
        if isinstance(expected, dict) and isinstance(actual, dict):
            keys = {k for k in expected.keys() | actual.keys()
                    if k not in actual or k not in expected or expected[k] != actual[k]}
            self.witness = tuple(render({k: table[k] for k in keys if k in table}) for table in (expected, actual))
        elif check in ("fresh execution", "ic execution"):
            # Preserve line and field identity even when a model edit changes a matching
            # value in the same row as a stale library result.
            def fields(rows):
                return [re.split(r" (?=library=|indexed=)", row) for row in rows]
            a, b = fields(expected), fields(actual)
            self.witness = tuple((i, j, x, y) for i, (xs, ys) in enumerate(zip_longest(a, b, fillvalue=()))
                                 for j, (x, y) in enumerate(zip_longest(xs, ys)) if x != y)
        else:
            self.witness = self.expected, self.actual
        self.diff = "".join(unified_diff(self.expected.splitlines(True), self.actual.splitlines(True),
                                         fromfile="expected", tofile="actual"))
        super().__init__(f"{check}\n{self.diff[:2000]}")


def save_diff(folder, error):
    (folder / "difference.patch").write_text(error.diff)
    clean, ic = entries(folder, "fresh"), entries(folder, "ic")

    def blocks(data):
        if data is None:
            return []
        return [f"{len(data)} bytes\n", *(data[i:i + 32].hex() + "\n" for i in range(0, len(data), 32))]

    with (folder / "raw.patch").open("w") as stream:
        for key in sorted(clean.keys() | ic.keys()):
            if clean.get(key) != ic.get(key):
                label = f"{key[0]} [{key[1]}]"
                stream.writelines(unified_diff(blocks(clean.get(key)), blocks(ic.get(key)),
                                               fromfile="fresh/" + label, tofile="ic/" + label))


def equal(check, expected, actual):
    if expected != actual:
        raise Difference(check, expected, actual)


def compiled_sources(task, body, prefix, executed):
    # A failed round can recompile an earlier file. Deletion can run a round with no sources.
    rounds = re.findall(r"^  Compile iteration:(?:\n    [^\n]*)*", body, re.M)
    equal(task + " compiler rounds", executed, bool(rounds))
    counts = re.findall(r"^  Total compiler iteration: (\d+)$", body, re.M)
    if counts:
        equal(task + " compiler round count", [str(len(rounds))], counts)
    # A misplaced input row cannot be silently discarded as unrelated log text.
    rows = [line for block in rounds for line in block.splitlines()[1:]]
    equal(task + " iteration rows", rows, re.findall(r"^    .+?\.kt(?: <-.*)?$", body, re.M))
    paths = {line[4:].partition(" <- ")[0].replace("\\", "/") for line in rows}
    equal(task + " unexpected sources", [], sorted(path for path in paths if not path.startswith(prefix)))
    return sorted(path.removeprefix(prefix) for path in paths)


def task_outcome(task, log):
    headers = re.finditer(r"^> Task (\S+)([^\n]*)(.*?)(?=^> Task |\Z)", log, re.M | re.S)
    groups = [(i, match) for i, match in enumerate(headers) if match[1] == task]
    outcomes = [match[2] for _, match in groups]
    equal(task + " outcome", True, bool(outcomes) and outcomes[0] in ("", " FAILED", " UP-TO-DATE"))
    starts = list(re.finditer(r"^" + re.escape(task) + r" \(Thread\[[^\n]+\]\) started\.$", log, re.M))
    equal(task + " starts", True, not starts or len(starts) == 1 and starts[0].start() < groups[0][1].start())
    if len(groups) > 1:
        # Gradle --info repeats a group header when another worker interrupted the output.
        # Require one real task start and one in-process compile across the resumed groups.
        equal(task + " outcomes", [""] * len(groups), outcomes)
        equal(task + " start count", 1, len(starts))
        indices = [i for i, _ in groups]
        equal(task + " interleaving", True, all(b > a + 1 for a, b in zip(indices, indices[1:])))
        events = [line for _, match in groups for line in match[3].splitlines()
                  if line.startswith((f"Task '{task}' is ", "i: Finished executing kotlin compiler"))]
        equal(task + " execution", [f"Task '{task}' is not up-to-date because:",
                                    "i: Finished executing kotlin compiler using IN_PROCESS strategy"], events)
    return outcomes[0].strip() or "SUCCESS"


def check_report(folder, log, dirty, recovery, deletion):
    report = (folder / "kotlin.txt").read_text()
    tasks = re.findall(r"^Task '([^']+)'.*?\n(.*?)(?=^Task '|\Z)", report, re.M | re.S)
    inputs = json.loads((folder / "sources.json").read_text())
    actual = {}
    for side in ("ic", "fresh"):
        for module in ("app", "api"):
            task = f":{side}:{module}:compileKotlin"
            sections = [text for name, text in tasks if name == task]
            equal(task + " report count", 1, len(sections))
            body = sections[0]
            outcome = task_outcome(task, log)
            executed = outcome != "UP-TO-DATE"
            if executed:
                equal(task + " compilation log", [f"Compilation log for task '{task}':"],
                      re.findall(r"^Compilation log.*$", body, re.M))
            prefix = f"{side}/{module}/src/main/kotlin/"
            compiled = compiled_sources(task, body, prefix, executed)
            # Gradle can discard input history on failure before KGP receives InputChanges.
            # Only that explicit Gradle decision permits a full recovery of the failed module.
            previous_failure = (recovery and task == ":ic:app:compileKotlin" and
                                f"Task '{task}' is not up-to-date because:\n  Task has failed previously.\n"
                                f"The input changes require a full rebuild for incremental task '{task}'." in log)
            full = side == "fresh" or dirty is None or previous_failure
            if full:
                expected = sorted(path.split("/src/main/kotlin/")[1] for path in inputs if path.startswith(module + "/"))
                equal(task + " clean", True, "Non-incremental compilation" in body and executed)
                if previous_failure:
                    equal(task + " recovery cause", True, "Non-incremental compilation will be performed: Unknown inputs changes" in body)
            else:
                expected = sorted(name.split("/", 1)[1] for name in dirty if name.startswith(module + "/"))
                changed = bool(expected) or (module == "app" and deletion)
                equal(task + " executed", changed, executed)
                if not changed:
                    equal(task + " skipped", True, "Compilation log" not in body)
                else:
                    equal(task + " incremental", True,
                          "Incremental compilation completed" in body and "Non-incremental compilation" not in body)
            equal(task + " invalidation", expected, compiled)
            actual[task] = {"status": outcome, "full": full, "sources": compiled}
    (folder / "invalidation.json").write_text(render(actual))


def diagnostic_rows(folder, log):
    by_side = {"ic": [], "fresh": []}
    project = folder.parent / "project"
    for line in re.findall(r"^(?:[ew]: |i: file:).+$", log, re.M):
        for side, entries in by_side.items():
            prefix = (project / side).as_uri() + "/"
            if line[3:].startswith(prefix):
                entries.append(line[:3] + line[3 + len(prefix):])
                break
        else:
            raise RuntimeError(f"Unattributed compiler diagnostic in {folder}: {line}")
    return by_side


def diagnostics(folder, log):
    by_side = diagnostic_rows(folder, log)
    equal("diagnostics", by_side["fresh"], by_side["ic"])
    return by_side["fresh"]


def entries(folder, side):
    # ZipFile.read(name) resolves all occurrences to the last entry.
    counts = Counter()
    result = {}
    with ZipFile(folder / (side + ".zip")) as archive:
        for item in archive.infolist():
            counts[item.filename] += 1
            result[item.filename, counts[item.filename]] = archive.read(item)
    return result


def contents(folder, side):
    items = entries(folder, side)
    equal("duplicate output", {}, {name: n for name, n in items if n > 1})
    return {name: data for (name, _), data in items.items()}


@dataclass
class Inventory:
    hashes: dict
    providers: list
    invokers: dict
    services: dict


def inventory(folder: Path, side):
    data = contents(folder, side)
    hashes = {key: sha256(value).hexdigest() for key, value in data.items()}
    providers = sorted(key for key in data if PROVIDER.search(key))
    # K2 emits static register lambdas inside the provider as well as nested callable classes.
    # Their method bodies and signatures are covered by the byte-for-byte class comparison.
    invokers = {key: sorted({s.decode() for s in re.findall(rb"register\$lambda(?:\$[0-9]+)+", data[key])})
                for key in providers}
    services = {key: data[key].decode().splitlines() for key in data if key.endswith("/" + SERVICE)}
    result = Inventory(hashes, providers, invokers, services)
    (folder / f"{side}.json").write_text(render(vars(result)))
    return result


def route_inventory(state, providers):
    expected = 1 if state.route and state.route.visibility else 0
    equal("route providers", expected, sum("/routes/" in name for name in providers))


def compare_outputs(folder, state, old):
    clean, ic = inventory(folder, "fresh"), inventory(folder, "ic")
    if not state.expected():
        # A failed module has no new reference bytecode. KGP must roll back its previous successful outputs.
        expected = {key: h for key, h in clean.hashes.items() if not key.startswith("app/build/")}
        expected.update({key: h for key, h in old.hashes.items() if key.startswith("app/build/")})
        equal("failed compilation rollback", expected, ic.hashes)
        return old
    if old:
        removed = set(old.providers) - set(clean.providers)
        stale = sorted(removed.intersection(ic.providers))
        equal("changed obsolete provider", {name: old.hashes[name] for name in stale},
              {name: ic.hashes[name] for name in stale})
        equal("retained provider", [], stale)
    route_inventory(state, ic.providers)
    equal("providers", clean.providers, ic.providers)
    equal("linked directories", clean.services, ic.services)
    equal("invokers", clean.invokers, ic.invokers)
    equal("bytecode", clean.hashes, ic.hashes)
    equal("service inventory", 3 if state.detached else 4, len(ic.services))  # app, API directory, API archive, external archive
    for name, entries in ic.services.items():
        equal(name + " providers", 1, len(entries))
        equal(name + " linked class", True, name.removesuffix(SERVICE) + entries[0].replace(".", "/") + ".class" in ic.hashes)
    equal("generated invokers", True, any(ic.invokers.values()))
    return ic


def build_result(folder, log, status):
    if not status:
        require_compilation(log, [":ic:app:compileKotlin", ":fresh:app:compileKotlin"])
    messages = diagnostic_rows(folder, log)
    rejected = set()
    for side, lines in messages.items():
        for line in lines:
            if line.startswith("e: "):
                match = re.match(r"e: (app|api)/src/main/kotlin/.+\.kt:\d+:\d+ .+", line)
                if not match:
                    raise RuntimeError(f"Unrecognized error in {folder}: {line}")
                rejected.add(f":{side}:{match[1]}:compileKotlin")
    causes = compilation_failures(log, status, rejected)
    return dict(status=status, failures=causes, diagnostics=messages)


def verify(folder, state, last_good, previous, edit, before, kotlin):
    log = (folder / "build.log").read_text()
    expected_failure = not state.expected()
    status = int((folder / "exit.txt").read_text())
    if status or expected_failure:
        evidence = build_result(folder, log, status)
        if status != int(expected_failure):
            raise Difference("build status", int(expected_failure), evidence)
    equal("cache used", [], re.findall(r"^> Task .+ FROM-CACHE$", log, re.M))
    errors = diagnostics(folder, log)
    if state.broken:
        equal("constructor diagnostic", [AMBIGUOUS], errors)
    elif expected_failure:
        equal("dependency diagnostics", dependency_errors(kotlin), errors)
    else:
        equal("unexpected diagnostics", [], errors)
    check_report(folder, log, state.dirty(last_good) if last_good else None,
                 before is not None and not before.expected(), edit["op"] == "delete")
    outputs = compare_outputs(folder, state, previous)
    for side in ("fresh", "ic"):
        equal(side + " execution", state.expected(), re.findall(r"^STATE\[" + side + r"\] (.*)$", log, re.M))
        equal(side + " compiler failure", expected_failure, f"> Task :{side}:app:compileKotlin FAILED" in log)
    return outputs
