"""Select the sample before observing compiler reachability or outcomes."""
from collections import Counter, defaultdict
import csv
import os
from hashlib import sha256
import json
from pathlib import Path
import subprocess

from mutation import ROOT, VERSIONS, call_sites
from .sources import Sources, write_source_tables

TOOLS = Path(__file__).parent
PACKAGE = "io/heapy/reflekt/plugin/"
PREFIX = "META-INF/kotlin/plugin/io.heapy.reflekt/versions/"
SEED = "reflekt-compiler-pilot-1"
PILOT = 128


def digest(value):
    return sha256(json.dumps(value, separators=(",", ":"), sort_keys=True).encode()).hexdigest()


def file_hash(path):
    return sha256(path.read_bytes()).hexdigest()


def quotas(counts, n):
    total = sum(counts.values())
    if not 0 < n <= total or min(counts.values()) <= 0:
        raise ValueError(f"Invalid allocation of {n} to {counts}")
    sizes = {k: c * n // total for k, c in counts.items()}
    ranked = sorted(counts, key=lambda k: (-(counts[k] * n % total), k))
    for group in ranked[:n - sum(sizes.values())]:
        sizes[group] += 1
    return sizes


def sample(sites, kind):
    eligible = defaultdict(list)
    for site in sites:
        if site["scope"] == "body":
            eligible[site["area"]].append(site["id"])
    sizes = {area: len(ids) for area, ids in eligible.items()}
    counts = quotas(sizes, PILOT) if kind == "pilot" else sizes
    chosen = set()
    for area, ids in eligible.items():
        ranked = sorted(ids, key=lambda key: digest([SEED, key]))
        chosen.update(ranked[:counts[area]])
    if len(chosen) != sum(counts.values()):
        raise ValueError("Missing or repeated candidate ID")
    return sorted(chosen)


def candidates(path):
    with path.open() as stream:
        rows = list(csv.reader(stream, delimiter="\t"))
    counts = Counter(tuple(row[:4]) for row in rows)
    for row in rows:
        version, owner, method, desc, scope, source, op, line, opcode, index = row
        # A DevKit actual can have different imports. Only a sole primitive return has
        # an unambiguous method-level identity independent of its source line.
        single_return = (scope == "body" and opcode == "172" and op in {"boolean-return", "int-return"}
                         and counts[version, owner, method, desc] == 1)
        yield row, single_return


def inventory(raw, sources=None):
    sites = {}
    locations = defaultdict(Counter)
    sources = sources or Sources(ROOT, VERSIONS)
    mappings = {}
    for candidate, single_return in candidates(raw / "sites.tsv"):
        version, owner, method, desc, scope, source, op, line, opcode, index = candidate
        row = sources.resolve(version, owner, source)
        if row.shared:
            continue
        actual = single_return and row.source.startswith("compiler/src/k")
        position = ("return", int(index)) if actual else int(line)
        key = (owner, method, desc, source, position, int(opcode), op)
        occurrence = locations[version][key]
        locations[version][key] += 1
        site_id = digest([key, occurrence])[:24]
        if owner.startswith(PACKAGE):
            suffix = owner.removeprefix(PACKAGE)
            area = suffix.split("/", 1)[0] if "/" in suffix else "root"
        else:
            area = owner.rpartition("/")[0].rpartition("/")[2] or "root"
        body = dict(id=site_id, area=area, owner=owner, method=method, descriptor=desc, scope=scope,
                    operation=op, bytecode_line=None if actual else int(line), opcode=int(opcode), occurrence=occurrence)
        site = sites.setdefault(site_id, {**body, "targets": {}})
        if any(site[k] != v for k, v in body.items()) or version in site["targets"]:
            raise ValueError(f"Duplicate or inconsistent candidate {body}")
        file, size = row.source, sources.sizes[row.source]
        number = int(line)
        if number > size:
            if (version, owner) not in mappings:
                smap = (raw / "smap" / version / (owner + ".txt")).read_text()
                mappings[version, owner] = call_sites(smap, source)
            number = mappings[version, owner].get(number, 0)
        if scope == "body" and not 1 <= number <= size:
            raise ValueError(f"Missing Kotlin source location for {owner}.{method} line {line}")
        site["targets"][version] = dict(path=file, line=number, instruction=int(index))
        if actual:
            site["targets"][version]["bytecode_line"] = int(line)
    if not sites or any(set(s["targets"]) != set(VERSIONS) for s in sites.values()):
        raise ValueError("DevKit variants do not describe the same mutation population")
    return sorted(sites.values(), key=lambda s: s["id"])


def java_tools(jar, compiler, work, selection=None):
    target = work / "tools"
    if selection is None:
        target.mkdir(parents=True)
        subprocess.run(["javac", "-proc:none", "--release", "17", "-cp", compiler, "-d", target,
                        TOOLS / "Hit.java", TOOLS / "Weaver.java"], check=True)
    args = [selection] if selection is not None else []
    subprocess.run(["java", "-cp", os.pathsep.join([str(target), str(compiler)]),
                    "Weaver", jar, work, *args], check=True)


def plan(jar, work, kind, fixtures):
    sources = Sources(ROOT, VERSIONS)
    methods = sources.bind(jar, work, PREFIX)
    sites = inventory(work, sources)
    selected = sample(sites, kind)
    files = {ROOT / path for path in sources.sizes} | set(fixtures)
    return dict(schema=2, population=kind, seed=SEED, compiler=file_hash(jar), versions=list(VERSIONS),
                inputs={p.relative_to(ROOT).as_posix(): file_hash(p) for p in sorted(files)},
                sources=sources.rows(False), shared=sources.rows(True),
                sites=sites, selected=selected, methods=methods)


def write_selection(plan, path, portion=None):
    sites = {s["id"]: s for s in plan["sites"]}
    with path.open("w") as stream:
        for slot, key in enumerate(plan["selected"]):
            s = sites[key]
            for v in VERSIONS:
                loc = s["targets"][v]
                print(v, s["owner"], s["method"], s["descriptor"], loc["instruction"],
                      s["opcode"], slot, int(portion is None or slot in portion), sep="\t", file=stream)
