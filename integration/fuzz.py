"""Seeded differential reflection tests. Publish the local fixture repository first."""
import argparse
import json
from pathlib import Path

from fuzz.build import KOTLIN, ROOT, variants
from fuzz.runner import batches, check, replay
from replay import revision


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--kotlin", choices=KOTLIN, default=KOTLIN[-1])
    parser.add_argument("--seed", type=int, default=731)
    parser.add_argument("--count", type=int, default=6, help="Global program count before sharding")
    parser.add_argument("--shards", type=int, default=1)
    parser.add_argument("--shard", type=int, action="append", help="Zero-based, repeatable. Default: all")
    parser.add_argument("--batch-size", type=int, default=32)
    parser.add_argument("--variant", choices=variants(), action="append", help="Repeatable. Default: full matrix")
    parser.add_argument("--plan", action="store_true", help="Print batch boundaries without compiling")
    parser.add_argument("--replay", type=Path, help="Run the recorded sources on both Kotlin versions")
    args = parser.parse_args()
    if args.replay:
        return replay(args.replay)
    modes = args.variant or list(variants())
    if len(set(modes)) != len(modes):
        parser.error("Choose distinct variants")
    try:
        plan = list(batches(args.count, args.shards, args.shard, args.batch_size))
    except ValueError as error:
        parser.error(str(error))
    if args.plan:
        print(json.dumps({"revision": revision(), "kotlin": args.kotlin, "seed": args.seed,
                          "modes": modes, "count": sum(map(len, plan)),
                          "batches": [[r.start, r.stop] for r in plan]}))
        return 0
    if not (ROOT / "build/repo").is_dir():
        parser.error("Run ./gradlew publishAllPublicationsToFixtureRepository first")
    print(f"Revision {revision()}")
    return check(args.seed, args.kotlin, modes, plan)


if __name__ == "__main__":
    raise SystemExit(main())
