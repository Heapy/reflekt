"""Directory protocol between the Kotlin generator and the existing Python campaign."""
import os
from pathlib import Path
import subprocess
from time import monotonic, process_time

import replay
from compiler_mutation.evidence import save
from compiler_mutation.plan import ROOT, file_hash
from fuzz import programs
from generate import FAMILIES, seeded
from signatures.runner import cpu

SCRIPT = ROOT / "integration/signatures.main.kts"


def script(*args):
    env = os.environ.copy()
    cache = Path(env.setdefault("KOTLIN_MAIN_KTS_COMPILED_SCRIPTS_CACHE_DIR", str(ROOT / "build/kts-cache")))
    cache.mkdir(parents=True, exist_ok=True)
    return subprocess.check_output(["kotlinr", "-J-XX:TieredStopAtLevel=1", SCRIPT, *map(str, args)],
                                   cwd=ROOT, env=env, text=True, timeout=120)


def recipes(src):
    header, _, *rows = (src / "recipes.csv").read_text().splitlines()
    if not header.startswith(("# signatures,2,", "# signatures,3,", "# signatures,4,")) or not rows:
        raise ValueError(f"Unknown or empty Kotlin batch in {src}")
    return tuple(rows)


def candidates(cases, key, observation):
    for line in script("shrink", key, observation, *cases).splitlines():
        yield tuple(line.split("|"))


def make_fixture(root, seed, command, *args):
    start, before = monotonic(), process_time() + cpu()
    src = root / "fixture"
    if command == "current":
        # Run the existing seeded generator on its two relevant families, Full only.
        offsets = [FAMILIES.index(name) for name in ("hierarchy", "types")]
        cases = tuple(seeded(seed, (i // 2) * len(FAMILIES) + offsets[i % 2]) for i in range(args[0]))
        programs.render(programs.Fixture(cases, focus=("full",)), src)
        sources = [ROOT / "integration/generate.py", Path(programs.__file__)]
    else:
        script(command, src, seed, *args)
        sources = [SCRIPT]
    save(root / "generation.json", dict(seconds=monotonic() - start, cpu=process_time() + cpu() - before,
         command=command, args=args, seed=seed, sources={str(p.relative_to(ROOT)): file_hash(p) for p in sources},
         sha256=replay.digest(src)))
    return src
