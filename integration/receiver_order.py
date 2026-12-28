"""Exercise the actual receiver workloads and verify their raw output independently of JMH."""
from pathlib import Path
import subprocess

from benchmark_forks import JAVA
from benchmark_inputs import fingerprint, resolved_jars

ORDER = Path(__file__).with_name("caller") / "ReceiverOrder.java"
RECEIVERS = (1, 32, 256, 1024)


def verify_order(raw, jars, counts):
    rows = raw.splitlines()
    if (not jars or jars[0]["name"] != "api-benchmarks.jar" or len(rows) != len(counts) + 1
            or rows[0].split() != [entry["sha256"] for entry in jars]):
        raise ValueError("Missing or mismatched receiver order probe")
    for n, line in zip(counts, rows[1:]):
        # Handler i adds (1000 + i) to 1234. Only invokePair subtracts the second argument.
        cycle = [v for i in range(2234, 2234 + n) for v in (i - 17, i, i, i)]
        if list(map(int, line.split())) != [n] + cycle * 2:
            raise ValueError(f"Wrong round-robin dispatch for {n} classes")


def probe(folder, engine, cp, jars, counts, *, env=None):
    raw = subprocess.check_output([*JAVA, "-XX:ActiveProcessorCount=2", "-cp", cp, ORDER, *map(str, counts)],
                                  text=True, timeout=180, env=env)
    (folder / f"{engine}.order").write_text(raw)
    verify_order(raw, jars, counts)


def capture(folder, paths, artifacts, counts=RECEIVERS):
    if not paths or paths.keys() != artifacts.keys():
        raise ValueError("Mismatched receiver order engines")
    for engine, cp in paths.items():
        jars = artifacts[engine]["classpath"]
        if resolved_jars(cp) != jars:
            raise ValueError(f"Receiver order classpath differs from JMH for {engine}")
        probe(folder, engine, cp, jars, counts)
    receipt = dict(driver=fingerprint(ORDER), files={e: fingerprint(folder / f"{e}.order") for e in paths})
    verify(folder, receipt, artifacts, paths, counts)
    return receipt


def verify(folder, receipt, artifacts, engines, counts=RECEIVERS):
    expected = {e: folder / f"{e}.order" for e in engines}
    if (set(artifacts) != set(engines) or set(folder.rglob("*.order")) != set(expected.values())
            or receipt != dict(driver=fingerprint(ORDER), files={e: fingerprint(f) for e, f in expected.items()})):
        raise ValueError("Unexpected receiver order inputs, missing or changed receipts")
    for engine, path in expected.items():
        verify_order(path.read_text(), artifacts[engine]["classpath"], counts)
