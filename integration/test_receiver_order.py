from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

from benchmark import API
from benchmark_inputs import CLASSPATH_PROTOCOL, fingerprint
from benchmark_matrix import ENGINES, verify_orders
from benchmark_runtime_pair import CACHE_ORDER_PROTOCOL, CACHE_PAIR_PREFIX, collect, verify_cache
from receiver_order import ORDER, RECEIVERS


class ReceiverOrderTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name)

    def archive(self, suite, engines, counts):
        folder = self.root / suite
        folder.mkdir(exist_ok=True)
        files, apps = {}, {}
        # The two Reflekt JVM engines can share application bytes and differ only in dependencies.
        for i, engine in enumerate(engines):
            jars = [dict(name="api-benchmarks.jar", sha256="a" * 64), dict(sha256=str(i) * 64)]
            apps[engine] = dict(classpath=jars)
            rows = [" ".join(j["sha256"] for j in jars)]
            for count in counts:
                results = [f"{2217+n} {2234+n} {2234+n} {2234+n}" for n in range(count)] * 2
                rows.append(" ".join([str(count), *results]))
            output = folder / f"{engine}.order"
            output.write_text("\n".join(rows) + "\n")
            files[engine] = fingerprint(output)
        return dict(driver=fingerprint(ORDER), files=files), apps

    def test_bad_wrap_stops_before_the_first_fork(self):
        folder = self.root / "before"
        folder.mkdir()
        jar = folder / "api-benchmarks.jar"
        jar.write_bytes(b"fixture")
        app = dict(name=jar.name, **fingerprint(jar))
        result = app["sha256"] + "\n1 2217 2234 2234 2234 2218 2234 2234 2234\n"
        with patch("receiver_order.subprocess.check_output", return_value=result), self.assertRaisesRegex(
                ValueError, "round-robin"):
            collect({"before": dict.fromkeys(API, str(jar))}, {"before": folder},
                    {"before": dict(artifacts=dict.fromkeys(API, dict(classpath=[app])))},
                    "cache", "smoke", "audit", selection="cache-1", caller_probe=True,
                    runner=lambda *args: self.fail("JMH reached"))

    def test_shard_replay_checks_every_engine_even_if_raw_digests_are_updated(self):
        receipt, apps = self.archive("cache", API, [32])
        data = dict(receiverOrder=receipt, artifacts=apps, runtimePair=CACHE_PAIR_PREFIX + "audit",
                    classpathProtocol=CLASSPATH_PROTOCOL, startupProtocol=CACHE_ORDER_PROTOCOL, suite="cache")
        folder = self.root / "cache"
        verify_cache(folder, data, "cache-32")
        with self.assertRaises(ValueError):
            verify_cache(folder, data, "cache-256")
        for engine in API:
            path = folder / f"{engine}.order"
            saved = path.read_text()
            for bad in (saved.replace("2265 2217", "2265 2248"), saved.replace("a" * 64, "b" * 64)):
                path.write_text(bad)
                receipt["files"][engine] = fingerprint(path)
                with self.subTest(engine=engine), self.assertRaises(ValueError):
                    verify_cache(folder, data, "cache-32")
            path.write_text(saved)
            receipt["files"][engine] = fingerprint(path)
        # Replacing an adapter with the fallback-enabled run keeps the same application SHA.
        path = folder / "reflekt.order"
        path.write_text((folder / "reflektFull.order").read_text())
        receipt["files"]["reflekt"] = fingerprint(path)
        with self.assertRaises(ValueError):
            verify_cache(folder, data, "cache-32")
        for file in folder.glob("*.order"):
            file.unlink()
        del data["receiverOrder"]
        for protocol in (4, 7, CACHE_ORDER_PROTOCOL):
            with self.assertRaises(ValueError):
                verify_cache(folder, dict(data, startupProtocol=protocol), "cache-32")

    def test_standalone_matrix_checks_both_suites_and_all_requested_sizes(self):
        for suite in ("cache", "receivers"):
            receipt, apps = self.archive(suite, ENGINES, RECEIVERS)
            report = dict(receiverOrder=receipt, receiverEngines=list(ENGINES),
                          artifacts={f"{suite}-{e}": a for e, a in apps.items()})
            verify_orders(self.root, report)
            (self.root / suite / "lite.order").unlink()
            with self.assertRaises(ValueError):
                verify_orders(self.root, report)
            del report["artifacts"][f"{suite}-lite"]
            del receipt["files"]["lite"]
            with self.assertRaises(ValueError):
                verify_orders(self.root, report)
