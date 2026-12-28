# Runtime reliability checks

Use JDK 17 and Python 3.10+ on Linux or macOS. Run these commands from the repository root.

```sh
python3 -m unittest discover -s integration -p test_runtime_stress.py
python3 integration/runtime_stress.py
python3 integration/runtime_stress.py --suite consumer --compiler 2.4.21
```

The default run covers core and the Kotlin 2.5.0 consumer. CI can split `--suite core` from `--suite consumer` and run each compiler in a separate checkout. Add `--offline` once dependencies are cached. Consumer runs publish only to the fixture repository under `build/repo`. Keep the logs, thread dumps and JSON from `build/reports/runtime-stress/` even when the job fails. Raw heap dumps and flight recordings can contain application data. Keep them local. Each attempt writes logs to a fresh directory. Only a successful run writes `summary.json`.

## Concurrency contracts

* [Lincheck](https://kotlinlang.org/docs/lincheck-getting-started.html) compares cache operations to an independent presence model. Only canonical unbound handles can populate the cache. Three fixed histories cover both cache transitions (two to three and four to five entries), equal copies and bound handles. Twenty generated histories run alongside them under both controlled scheduling and ordinary JVM scheduling.
* [JCStress](https://github.com/openjdk/jcstress/blob/master/README.md) checks visibility on the JVM. A cache read concurrent with publication may miss or see a fully initialized value. Readers must agree on one complete metadata snapshot. A provider can retain a callable across competing initializers. Only the winning snapshot can bind it, and both typed and reflective calls must reach its body. A shared handle may observe the old or new permission during a write. After synchronization it must observe the update. A check followed by a call is not atomic. Equal, distinct private handles never share a grant.
* A three-thread cycle in file publication fails one request and releases the others. A provider failure reaches the initiating caller. Waiters retry and share one completed value. The consumer races directory and catalog discovery under sibling class loaders, closes warmed loaders during lookup and then reclaims them before the next round.
* The generated suspend adapter must deliver one terminal outcome. Both positional and named calls exercise cancellation before resumption, resumption before cancellation, concurrent cancellation and two competing resume attempts. The last case requires exactly one rejected resume.

## Retention contract

The isolated [consumer](../retention) runs with a 64 MiB heap and 96 MiB metaspace. It has Lite and excludes Full, fallback providers and the payload from its host classpath. Each of 20 windows releases 50,000 receivers in batches of up to 4,096 and 50 class loaders. Two equal bound references exchange a parameter key for every receiver. Loader checks include private invocation, guarded name tables, generic type substitution and Lite adapters.

Every tracked weak reference must clear and reach its queue. Each cohort allows up to 256 allocations of 256 KiB with a 2 MiB rolling buffer, repeated GC requests and queue waits. Deliberately held receiver and loader controls must remain reachable. Three negative runs each retain one object. A bound handle pins its receiver. A type entry or a private Lite handle pins its loader. Reproduce the Lite control after a consumer run with the following command. Expect exit code 1 and `retention lite live=1 enqueued=7 expected=8`.

```sh
java -Xmx64m -XX:MaxMetaspaceSize=96m -cp "$(cat integration/retention/build/host.cp)" \
  stress.RetentionKt "$(cat integration/retention/build/payload.cp)" lite
```

After five warm-up windows, compare median used heap after GC in windows 6–10 and 16–20. Reject growth above 512 KiB, two pressure allocations. This also catches retained state unrelated to the tracked objects. No drift allowance applies to the reference counts.

Worker failures print thread stacks. The launcher requests JVM thread dumps on timeout. A failed retention run triggers a diagnostic replay. Inspect `jfr-summary.log` and `retention-gc.log` in CI or open `retention.jfr` and `heap.hprof` locally. The original failure remains fatal.
