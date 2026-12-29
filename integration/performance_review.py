"""Summarize verified resource observations without pooling samples or changing budget decisions."""
from jit_evidence import body_dispatch


def memory_rows(reports, kotlin_versions):
    for row in reports.get("metadata", {}).get("observations", ()):
        if (row["engine"] == "reflekt" and row["touched"] == row["classes"]
                and row["metric"] in ("Live heap", "Metaspace")):
            yield f"Catalog {row['classes']} × {row['width']}", row
    for suite, strategy in (("memory", "In-process"), ("memory-daemon", "Two daemons")):
        if suite not in reports:
            continue
        for kotlin in kotlin_versions:
            sample = reports[suite][kotlin]
            for row in sample["observations"]:
                if row["model"] == "indexed" and row["metric"] in ("Peak RSS", "Gradle peak RSS", "Kotlin daemon peak RSS"):
                    yield f"{strategy} · Kotlin {kotlin} · {row['task']}", row


def size_table(reports, kotlin_versions):
    rows = list(memory_rows(reports, kotlin_versions))
    if "dex" in reports:
        for kotlin in kotlin_versions:
            for name, metric in (("bytes", "DEX"), ("compressedBytes", "Compressed DEX")):
                row = reports["dex"][kotlin][name]
                rows.append((f"R8 · Kotlin {kotlin}", dict(row, metric=metric, unit="B", change95=None)))
    if not rows:
        return []
    lines = ["## Retained metadata, build memory and DEX", "",
             "Catalog rows touch every class. Builds index every class. Each interval describes the paired change "
             "in the stated unit. The Gradle and Kotlin processes can peak at different times. DEX sizes are exact.", "",
             "| Workload | Metric | Unit | Before | After | Change, 95% |",
             "|---|---|---|---:|---:|---:|"]
    for label, row in rows:
        ci = row["change95"]
        interval = "—" if ci is None else f"{ci[0]:+.2f} … {ci[1]:+.2f}"
        digits = 0 if row["unit"] == "B" else 2
        lines.append(f"| {label} | {row['metric']} | {row['unit']} | {row['before']:.{digits}f} | "
                     f"{row['after']:.{digits}f} | {interval} |")
    return [*lines, ""]


def receiver_table(reports, checks):
    if "jit" not in reports:
        return []
    timings = {(r["scope"], r["metric"]): r["state"] for r in checks if r["unit"] == "ns/op" and not r["source"]}
    cases = {}
    for row in reports["jit"]["observations"]:
        pair = cases.setdefault((row["engine"], row["classes"]), {})
        if row["side"] in pair:
            raise ValueError("Duplicate receiver diagnostic")
        pair[row["side"]] = row
    if not cases:
        raise ValueError("Empty receiver diagnostics")
    lines = ["## Single-worker pair invocation", "",
             "The time decision comes from the matching cache workload. The independent JIT run records C2 body "
             "dispatch and caller allocation. Young G1 pause counts include setup, warm-up and controls. "
             "An unavailable caller profile means C2 declined to inline the route.", "",
             "| Engine | Classes | Time | Caller dispatch | Standalone dispatch | Caller B/op | Young pauses |",
             "|---|---:|---|---|---|---:|---:|"]
    for (engine, count), pair in cases.items():
        if set(pair) != {"before", "after"}:
            raise ValueError("Incomplete receiver diagnostic")
        key = f"cache-{count}", f"cache · {engine} invokePair-{count}-1"
        state = timings.get(key, "unmeasured")
        values = [pair["before"], pair["after"]]
        columns = [" → ".join(read(row) for row in values) for read in (
            body_dispatch, lambda r: body_dispatch(r["standalone"]), lambda r: f"{r['bytesPerOp']:g}",
            lambda r: str(r["processPauses"].get("Young", 0)),
        )]
        lines.append(f"| {engine} | {count} | {state} | " + " | ".join(columns) + " |")
    return [*lines, ""]
