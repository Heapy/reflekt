import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import benchmark_runtime_pair as pairs
import benchmark_typed as typed
from benchmark_inputs import CLASSPATH_PROTOCOL
from compare_budgets import compare
from gc_rates import diagnose
from test_benchmark_runtime_pair import measurement

SCOPE = "typed-invoke"


class TypedInvokeTest(unittest.TestCase):
    def test_isolated_scope_runs_balanced_pairs_with_full_for_each_shape(self):
        names = ("invoke-1", "invoke-32")
        self.assertEqual(pairs.SELECTIONS[SCOPE], {SCOPE: names})
        schedule = pairs.schedule(SCOPE, "standard", selection=SCOPE)
        self.assertEqual(schedule["cold"], [])
        self.assertEqual(len(schedule["warm"]), 12)
        for engine in ("full", "reflekt"):
            for name in names:
                orders = [first for batch in schedule["warm"] for e, op, first in batch if (e, op) == (engine, name)]
                self.assertIn(orders, [list(pairs.SIDES) * 6, list(reversed(pairs.SIDES)) * 6])
        self.assertTrue(all(len(batch) == 4 for batch in schedule["warm"]))
        with self.assertRaises(ValueError):
            pairs.schedule(SCOPE, "standard", 3, selection=SCOPE)
        with self.assertRaisesRegex(ValueError, "baseline"):
            typed.install({}, {"before": {"revision": "e92c25f7"}})

    @staticmethod
    def code(key, engine):
        lookup = "indexedSingleMember:" if engine == "reflekt" else "KClass.getMembers:"
        return "\n\n".join((
            f"public perf.TypedRoute(T); {lookup} beforeCheckcastToFunctionOfArity:",
            "public final int invoke(); iconst_1 kotlin/jvm/functions/Function2.invoke:",
            "public int invoke(); iand aaload perf/TypedRoute.invoke:()I",
            "private void probe(); Method invoke:()I perf/AllocationProbe.result:I",
            "perf/AllocationProbe.run: TypedInvoke_jmhType.setup:()V",
            "public static void invoke_avgt_jmhStub( TypedInvoke_jmhType.invoke:()I",
            f"class {typed.owner(key, engine)} ",
            "public java.lang.Object invoke(java.lang.Object, java.lang.Object); kotlin/jvm/functions/Function2.invoke:",
        ))

    def test_reject_lookup_call_direct_dispatch_and_bypassed_probes(self):
        code = self.code("before", "reflekt")
        typed.verify_bytecode(code, "before", "reflekt")
        for old, new in (("indexedSingleMember:", "KClass.getMembers:"), ("Function2.invoke:", "KCallable.call:"),
                         ("iconst_1", "iconst_1 Sample.plus:"), ("iand", "nop"), ("TypedRoute.invoke", "other"),
                         ("Method invoke:", "Method other:"), ("TypedInvoke_jmhType.invoke:", "other:")):
            with self.subTest(old=old), self.assertRaises(ValueError):
                typed.verify_bytecode(code.replace(old, new, 1), "before", "reflekt")

    def test_new_candidate_must_dispatch_without_a_vararg_array(self):
        old = self.code("after", "reflekt")
        scalar = "io/heapy/reflekt/invocation/PairInvoker.invokePair:"
        read = "getfield // Field pair:Lio/heapy/reflekt/invocation/PairInvoker;"
        code = old.replace("; kotlin/jvm/functions/Function2.invoke:", f"; {read} {scalar} areturn anewarray")
        typed.verify_pair_dispatch(code)
        previous = [old, code.replace("Field pair:", "Field GeneratedFunction.pair:")]
        previous.extend(code.replace(scalar, op + " " + scalar)
                        for op in ("anewarray", "typed:", "instanceof", "checkcast", "getfield"))
        for candidate in previous:
            with self.assertRaises(ValueError):
                typed.verify_pair_dispatch(candidate)

    def test_each_provider_supplies_the_scalar_body_exactly_once(self):
        link = ":invokePair:()Lio/heapy/reflekt/invocation/PairInvoker;"
        code = "\n\n".join(f"{link} (java.lang.Object, java.lang.Object); Method perf/{owner}.plus:(I)I"
                            for owner in ["Sample", *(f"TypedSample{i}" for i in range(1, 32))])
        typed.verify_pair_bodies(code)
        for old, new in [(link, ""), ("TypedSample1.", "Sample."), ("Method", "anewarray Method"),
                         ("java.lang.Object,", "java.lang.Object[],")]:
            with self.subTest(old=old), self.assertRaises(ValueError):
                typed.verify_pair_bodies(code.replace(old, new, 1))

    def recorded_pair(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        root = Path(temporary.name)
        folders = {key: root / key / SCOPE for key in pairs.SIDES}
        paths = {key: {engine: key + "/" + engine for engine in typed.ENGINES} for key in pairs.SIDES}
        info = {}
        digest = dict(sha256="a" * 64, bytes=42)
        published = {m: digest for m in ("reflekt-core", "reflekt-runtime")}
        for key, folder in folders.items():
            folder.mkdir(parents=True)
            artifacts = {}
            for engine in typed.ENGINES:
                names = ["api-benchmarks.jar", "kotlin-stdlib-2.5.0.jar"]
                names += ["kotlin-reflect-2.5.0.jar"] if engine == "full" else [m + "-1.jar" for m in published]
                artifacts[engine] = dict(jars=dict.fromkeys(names, 42), classpath=[dict(name=n, **digest) for n in names])
                (folder / f"{engine}.typed.txt").write_text(self.code(key, engine))
                for name, case in typed.CASES.items():
                    (folder / f"{engine}-{name}.setup.txt").write_text(f"{case['count']} {typed.owner(key, engine)}")
            info[key] = dict(platform="host", java="jdk", profile="standard", suite=SCOPE,
                             revision=typed.BASELINE if key == "before" else "a" * 40, dirty=False,
                             published=published, artifacts=artifacts, classpathProtocol=CLASSPATH_PROTOCOL,
                             workload=dict(kotlin="2.5.0", sha256="d" * 64, origin="fixture",
                                           bytecode=dict.fromkeys(typed.ENGINES, "e" * 64)))

        events = []

        def jmh(path, benchmark, target, settings, *, count, threads):
            events.append(("jmh", path, str(count)))
            candidate = path == "after/reflekt"
            row = measurement(benchmark)
            row.update(params={"count": str(count)}, warmupTime="1 s", measurementTime="1 s",
                       warmupIterations=4, measurementIterations=6)
            row["primaryMetric"]["rawData"] = [[11 if candidate and count == 32 else 10] * 6]
            row["secondaryMetrics"]["gc.alloc.rate.norm"]["rawData"] = [[1 if candidate and count == 1 else 0] * 6]
            target.write_text(json.dumps([row]))
            return [row]

        def mx(command, **kwargs):
            path, main, count, operations, warmup, batches = command[-6:]
            events.append(("mx", path, count))
            self.assertEqual((main, operations, warmup, batches), ("perf.TypedInvoke", "262144", "8", "6"))
            sample = "1" if path == "after/reflekt" and count == "32" else "0"
            return f"{count} {typed.owner(*path.split('/'))} 4096 0 262144 {operations}" + (" " + sample) * 6

        with patch.object(typed.subprocess, "check_output", side_effect=mx):
            pairs.collect(paths, folders, info, SCOPE, "standard", "paired", selection=SCOPE, runner=jmh)
        self.assertEqual(len(events), 4 * 4 * 12)
        for i in range(0, len(events), 4):
            a, b, x, y = events[i:i + 4]
            self.assertEqual((x, y), (("mx", *b[1:]), ("mx", *a[1:])))

        pairs.summarize_pair(root, "standard", info, SCOPE)
        return root, folders

    def test_replay_raw_pairs_and_block_each_regression_independently(self):
        root, folders = self.recorded_pair()

        def replay():
            return compare(root, typed.BASELINE, "a" * 40, "standard", selection=SCOPE)

        outcome = replay()
        self.assertEqual(outcome["counts"], {"met": 3, "missed": 3})
        self.assertFalse(outcome["met"])
        self.assertCountEqual([row.get("source") for row in outcome["blockers"]], [None, "JMH GC", "ThreadMXBean"])
        after = folders["after"]
        for file, old, new in (("forks/0/full-invoke-1.mx", "4096 0", "4096 1"),
                               ("forks/0/reflekt-invoke-32.mx", "32 ", "1 "),
                               ("reflekt-invoke-1.setup.txt", "SharedFunction", "FunctionTwo"),
                               ("measurements.json", '"batches": [', '"batches": [1,'),
                               ("measurements.json", '"classpathProtocol": 1', '"classpathProtocol": 0'),
                               ("jmh-full.json", '"count": "32"', '"count": "1"')):
            target = after / file
            saved = target.read_text()
            self.assertIn(old, saved)
            target.write_text(saved.replace(old, new, 1))
            with self.subTest(file=file, old=old), self.assertRaises(ValueError):
                replay()
            self.assertFalse((root / "budget-status.json").exists())
            target.write_text(saved)
        extra = after / "jmh-lite.json"
        extra.write_text("[]")
        with self.assertRaisesRegex(ValueError, "inventory"):
            replay()
        extra.unlink()
        (after / "forks/0/full-invoke-32.mx").unlink()
        with self.assertRaisesRegex(ValueError, "trials"):
            replay()

    def test_optional_gc_profiler_data_cannot_change_a_paired_verdict(self):
        root, folders = self.recorded_pair()

        def replay():
            return compare(root, typed.BASELINE, "a" * 40, "standard", selection=SCOPE)

        outcome = replay()
        # Ordinary replay also works for historical forks without the optional profiler metric.
        with self.assertRaisesRegex(ValueError, "gc.alloc.rate"):
            diagnose(root, typed.BASELINE, "a" * 40, SCOPE)
        for side, folder in folders.items():
            for path in folder.glob("forks/*/*-invoke-1.json"):
                entry, = json.loads(path.read_text())
                rate = 1.e8 / 1024**2 if side == "after" and path.name.startswith("reflekt-") else 0.
                entry["secondaryMetrics"]["gc.alloc.rate"] = dict(rawData=[[rate] * 6], scoreUnit="MB/sec", score=rate)
                path.write_text(json.dumps([entry]))
        original = (root / "budget-status.json").read_bytes()
        result = diagnose(root, typed.BASELINE, "a" * 40, SCOPE)
        self.assertEqual(original, (root / "budget-status.json").read_bytes())
        self.assertEqual(1.e8, result["diagnostics"][f"{SCOPE} · reflekt invoke-1"]["profilerBps"]["after"])
        self.assertEqual(outcome, replay())
        control = folders["after"] / "forks/0/full-invoke-1.json"
        entry, = json.loads(control.read_text())
        entry["secondaryMetrics"]["gc.alloc.rate"]["rawData"][0].pop()
        control.write_text(json.dumps([entry]))
        with self.assertRaisesRegex(ValueError, "gc.alloc.rate"):
            diagnose(root, typed.BASELINE, "a" * 40, SCOPE)
        self.assertEqual(outcome, replay())
