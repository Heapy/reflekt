"""Bind every DevKit class to one production source before selecting mutation sites."""
from collections import Counter
import csv
from dataclasses import asdict, dataclass
import re
from zipfile import ZipFile


@dataclass
class Source:
    version: str
    source: str
    classes: int = 0
    methods: int = 0
    body_methods: int = 0
    body_candidates: int = 0

    @property
    def shared(self):
        return not self.source.startswith("compiler/src/")


class Sources:
    def __init__(self, root, versions):
        self.by_name = {}
        self.sizes = {}
        for v in versions:
            target = "k" + v.replace(".", "") + "Main"
            for folder in ("compiler/src/commonMain/kotlin", f"compiler/src/{target}/kotlin",
                           "compiler/shared", "shared"):
                for file in sorted((root / folder).rglob("*.kt")):
                    text = file.read_text()
                    package = re.search(r"(?m)^[ \t]*package[ \t]+([\w.`]+)", text)
                    namespace = package[1].replace(".", "/").replace("`", "") if package else ""
                    key = (v, namespace, file.name)
                    path = file.relative_to(root).as_posix()
                    if key in self.by_name:
                        raise ValueError(f"Ambiguous source {key}: {path}, {self.by_name[key].source}")
                    self.by_name[key] = Source(v, path)
                    self.sizes[path] = len(text.splitlines())

    def resolve(self, version, owner, source):
        key = (version, owner.rpartition("/")[0], source)
        if key not in self.by_name:
            raise ValueError(f"Missing production source for {owner} in {version}: {source}")
        return self.by_name[key]

    def rows(self, shared):
        return [asdict(r) for r in sorted(self.by_name.values(), key=lambda s: (s.version, s.source))
                if r.shared == shared]

    @staticmethod
    def read_classes(jar, raw, prefix):
        with ZipFile(jar) as archive:
            payload = [n for n in archive.namelist() if n.startswith(prefix) and n.endswith(".class")]
        classes = {}
        with (raw / "classes.tsv").open() as stream:
            for v, owner, source, outer, methods in csv.reader(stream, delimiter="\t"):
                if (v, owner) in classes:
                    raise ValueError(f"Duplicate payload class {v}: {owner}")
                classes[v, owner] = (source, outer, int(methods))
        if sorted(payload) != sorted(f"{prefix}{v}/{owner}.class" for v, owner in classes):
            raise ValueError("Class inventory does not match the DevKit payload")
        return classes

    def bind(self, jar, raw, prefix):
        classes = self.read_classes(jar, raw, prefix)
        owners = {}
        for key, (source, outer, _) in classes.items():
            v, owner = key
            # An inlined stdlib wrapper may inherit the stdlib SourceFile. Count its
            # methods on the enclosing class, but never guess a site location.
            if ("$$inlined$" in owner and (v, outer) in classes
                    and (v, owner.rpartition("/")[0], source) not in self.by_name):
                row = self.resolve(v, outer, classes[v, outer][0])
            else:
                row = self.resolve(v, owner, source)
            owners[key] = row
            row.classes += 1
        methods, counts, expected = [], Counter(), {}
        for line in (raw / "methods.tsv").read_text().splitlines():
            v, owner, name, desc, scope, source, count = line.split("\t")
            key = v, owner
            if key not in classes or classes[key][0] != source:
                raise ValueError(f"Unmatched method owner: {line}")
            identity = (v, owner, name, desc, scope, source)
            if identity in expected:
                raise ValueError(f"Duplicate method: {line}")
            expected[identity] = int(count)
            counts[key] += 1
            row = owners[key]
            row.methods += 1
            if scope == "body":
                row.body_methods += 1
                row.body_candidates += int(count)
            if not row.shared:
                methods.append(line)
        if any(counts[key] != data[2] for key, data in classes.items()):
            raise ValueError("Missing or repeated payload methods")
        verify_instructions(raw, expected)
        return sorted(methods)


def verify_instructions(raw, expected):
    actual, seen = Counter(), set()
    with (raw / "sites.tsv").open() as stream:
        for fields in csv.reader(stream, delimiter="\t"):
            location = (*fields[:4], int(fields[-1]))
            if location in seen:
                raise ValueError(f"Repeated instruction {location}")
            seen.add(location)
            actual[tuple(fields[:6])] += 1
    if actual != Counter(expected):
        raise ValueError("Candidate instructions do not match method totals")


def source_tables(plan):
    if plan.get("schema", 1) == 1:
        return ()
    if plan["schema"] != 2:
        raise ValueError("Unknown compiler inventory format")
    return "sources", "shared"


def write_source_tables(out, plan):
    for key in source_tables(plan):
        with (out / (key + ".tsv")).open("w", newline="") as stream:
            writer = csv.DictWriter(stream, fieldnames=Source.__annotations__, delimiter="\t")
            writer.writeheader()
            writer.writerows(plan[key])
