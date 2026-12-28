"""Select the sample before observing compiler reachability or outcomes."""
from collections import Counter, defaultdict
import csv
import os
from hashlib import sha256
import json
from pathlib import Path
import subprocess

from mutation import ROOT, VERSIONS, call_sites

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


def inventory(raw):
    sites = {}
    locations = defaultdict(Counter)
    sources = {}
    mappings = {}
    with (raw / "sites.tsv").open() as stream:
        for version, owner, method, desc, scope, source, op, line, opcode, index in csv.reader(stream, delimiter="\t"):
            if version not in VERSIONS or not owner.startswith(PACKAGE):
                raise ValueError(f"Unexpected DevKit target {version}: {owner}")
            key = (owner, method, desc, source, int(line), int(opcode), op)
            occurrence = locations[version][key]
            locations[version][key] += 1
            site_id = digest([key, occurrence])[:24]
            suffix = owner.removeprefix(PACKAGE)
            area = suffix.split("/", 1)[0] if "/" in suffix else "root"
            body = dict(id=site_id, area=area, owner=owner, method=method, descriptor=desc, scope=scope,
                        operation=op, bytecode_line=int(line), opcode=int(opcode), occurrence=occurrence)
            site = sites.setdefault(site_id, {**body, "targets": {}})
            if any(site[k] != v for k, v in body.items()) or version in site["targets"]:
                raise ValueError(f"Duplicate or inconsistent candidate {body}")
            rel = owner.rsplit("/", 1)[0] + "/" + source
            if (version, rel) not in sources:
                target = "k2421Main" if version == "2.4.21" else "k250Main"
                files = [ROOT / "compiler/src" / folder / "kotlin" / rel for folder in ("commonMain", target)]
                file, = [f for f in files if f.is_file()]
                sources[version, rel] = (file.relative_to(ROOT).as_posix(), len(file.read_bytes().splitlines()))
            file, size = sources[version, rel]
            number = int(line)
            if number > size:
                if (version, owner) not in mappings:
                    smap = (raw / "smap" / version / (owner + ".txt")).read_text()
                    mappings[version, owner] = call_sites(smap, source)
                number = mappings[version, owner].get(number, 0)
            if scope == "body" and not 1 <= number <= size:
                raise ValueError(f"Missing Kotlin source location for {owner}.{method} line {line}")
            site["targets"][version] = dict(path=file, line=number, instruction=int(index))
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
    sites = inventory(work)
    selected = sample(sites, kind)
    sources = {t["path"] for s in sites for t in s["targets"].values()}
    files = {ROOT / path for path in sources} | set(fixtures)
    methods = sorted((work / "methods.tsv").read_text().splitlines())
    return dict(schema=1, population=kind, seed=SEED, compiler=file_hash(jar), versions=list(VERSIONS),
                inputs={p.relative_to(ROOT).as_posix(): file_hash(p) for p in sorted(files)},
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
