"""Read the actual guide snippets and resolve every local HTML link, asset and fragment."""
from html.parser import HTMLParser
import json
from pathlib import Path
import re
import shlex
import subprocess
from urllib.parse import unquote, urlsplit

from . import GROUP, LIBRARIES, ROOT, VERSION, require

GUIDE = """
full_before full_after lite_before lite_after manual_list discovered_list counter handlers
public_settings public_build checkout local_settings local_build features report commands
objects classes names functions filters user constructor named factories methods age copy
cast generic dynamic report_import lite_constructor disable fallback closed
publish_catalog portable_build portable_code verify
""".split()


class Document(HTMLParser):
    def __init__(self, path):
        super().__init__()
        self.links, self.anchors, self.examples = [], set(), []
        self.pre = False
        self.feed(path.read_text(encoding="utf-8"))
        self.close()

    def handle_starttag(self, tag, attrs):
        attrs = dict(attrs)
        for key in ("href", "src", "poster", "data-src"):
            if attrs.get(key):
                self.links.append(attrs[key])
        if attrs.get("id"):
            self.anchors.add(attrs["id"])
        if tag == "a" and attrs.get("name"):
            self.anchors.add(attrs["name"])
        if tag == "pre":
            self.examples.append("")
            self.pre = True

    def handle_endtag(self, tag):
        if tag == "pre":
            self.pre = False

    def handle_data(self, text):
        if self.pre:
            self.examples[-1] += text


def repository_link(target):
    """Check links to tracked sources and workflows against this checkout."""
    reference = re.fullmatch(r"/Heapy/reflekt/(blob/master|tree/master|actions/workflows)/(.+)", unquote(target.path))
    if target.hostname != "github.com" or not reference:
        return None
    kind, path = reference.groups()
    base = ROOT / ".github/workflows" if kind == "actions/workflows" else ROOT
    file = (base / path).resolve()
    if not file.is_relative_to(base) or not (file.is_dir() if kind == "tree/master" else file.is_file()):
        return "missing repository path"
    if file.suffix == ".md" and target.fragment:
        headings = re.findall(r"^#+ (.+)$", file.read_text(), re.M)
        anchors = {re.sub(r"[^\w -]", "", title.lower()).replace(" ", "-") for title in headings}
        if unquote(target.fragment) not in anchors:
            return "missing Markdown heading"
    return None


def links(site, output):
    site = site.resolve()
    docs = {page: Document(page) for page in site.rglob("*.html")}
    paths = {site / name for name in ("index.html", "operations.html", "performance.html", "migration.html")}
    require(paths <= docs.keys() and paths <= {site / p.relative_to(site / VERSION) for p in docs
                                               if p.is_relative_to(site / VERSION)}, "Incomplete versioned guide")
    for name in ("operations.html", "performance.html", "migration.html", "measurements.json"):
        require((site / name).read_bytes() == (site / VERSION / name).read_bytes(), f"Different guides: {name}")
    json.loads((site / "measurements.json").read_bytes())
    require("KCallable.callSuspendBy" in (site / "operations.html").read_text(), "Missing operation table")
    api = site / VERSION / "api"
    for root in (site, site / VERSION, api, *(api / f"reflekt-{name}" for name in LIBRARIES)):
        index = root / "index.html"
        require(index in docs and index.stat().st_size, f"Empty or missing {index}")
    for module in LIBRARIES:
        folder = api / f"reflekt-{module}"
        require(len(list(folder.rglob("*.html"))) > 1, f"No Dokka API for {module}")

    problems, external = [], set()
    count = 0
    for page, doc in docs.items():
        for link in doc.links:
            target = urlsplit(link)
            path = unquote(target.path)
            if target.hostname == "heapy.github.io" and path.startswith("/reflekt/"):
                other = site / path.removeprefix("/reflekt/")
            elif target.netloc or target.scheme:
                if target.scheme in ("https", "http"):
                    external.add(link)
                    problem = repository_link(target)
                    if problem:
                        problems.append((str(page.relative_to(site)), link, problem))
                continue
            elif path.startswith("/reflekt/"):
                other = site / path.removeprefix("/reflekt/")
            else:
                other = page.parent / path if path else page
            other = other.resolve()
            if other.is_dir():
                other /= "index.html"
            count += 1
            if not other.is_relative_to(site) or not other.is_file():
                problems.append((str(page.relative_to(site)), link, "missing file"))
            elif target.fragment and other in docs:
                labels = docs[other].anchors
                if target.fragment not in labels and unquote(target.fragment) not in labels:
                    problems.append((str(page.relative_to(site)), link, "missing fragment"))
    output.write_text(json.dumps({"pages": len(docs), "internal": count, "external": sorted(external),
                                  "invalid": problems}, indent=2) + "\n")
    require(not problems, f"Broken site references, see {output}: {problems[:5]}")
    return count


def examples(source=ROOT, pages=None):
    pages = pages or source / "docs"
    snippets = {}
    groups = {"index": GUIDE, "performance": ["perf_index", "measure"], "migration": ["migrate", "java_handle", "upgrade"],
              "operations": []}
    for page, keys in groups.items():
        snippets.update(dict(zip(keys, Document(pages / (page + ".html")).examples, strict=True)))
    for key, name in (("readme", "README.md"), ("optimizations", "docs/architecture.md")):
        [code] = re.findall(r"^```kotlin\n(.*?)^```",
                            (source / name).read_text(), re.M | re.S)
        snippets[key] = code
    # The release is explicitly a preview. Require the exact repository and version deltas.
    local = snippets["local_settings"]
    repo = '        maven { url = uri("/path/to/reflekt/build/repo") }\n'
    require(local.count(repo) == 2 and local.replace(repo, "").split() == snippets["public_settings"].split(),
            "Snapshot and release repositories diverge")
    public = f'id("{GROUP}") version "{VERSION.removesuffix("-SNAPSHOT")}"'
    snapshot = f'id("{GROUP}") version "{VERSION}"'
    require(snippets["public_build"].count(public) == 1 and
            snippets["public_build"].replace(public, snapshot) == snippets["local_build"],
            "Snapshot and release plugin examples diverge")
    rebuild, graph = [shlex.split(line) for line in snippets["upgrade"].splitlines()]
    require(rebuild[0] == graph[0] == "./gradlew" and {"clean", "build", "--refresh-dependencies"} <= set(rebuild)
            and rebuild.index("clean") < rebuild.index("build") and ":app:dependencies" in graph
            and ["--configuration", "runtimeClasspath"] == graph[-2:], "Incomplete rebuild instructions")
    for command in ("checkout", "commands", "publish_catalog", "verify", "measure", "upgrade"):
        subprocess.run(["bash", "-n"], input=snippets[command], text=True, check=True)
    return snippets


if __name__ == "__main__":
    count = links(ROOT / "build/site", ROOT / "build/site-links.json")
    print(f"Verified {count} local documentation references")
