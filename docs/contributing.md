# Verifying changes

Run the [build and consumer matrix](../README.md#build-and-verify) before submitting changes.

* Put small compiler regressions under `compiler/src/commonTest/data/box`. Each file defines a `box()` returning `"OK"`. DevKit generates tests for each compiler.
* Test metadata and invocation without a compiler plugin in `core/src/test`. Check the standard adapter in `runtime/src/test` and discovery in `dsl/src/test`.
* Run `./gradlew -p testkit test -Pcompiler=2.5.0` for the published plugin, with the same fixture repository. Repeat with `2.4.21`. The external build uses its own Gradle home. Inspect `testkit/build/consumers/*-<version>-*/*.log` for task outcomes and runtime classpaths.
* Exercise packaging, classpath boundaries, bytecode and incremental changes in `integration/check.sh`. The script copies the fixture under `build/consumer-<version>` before editing sources. Add literal calls to `FastPath.kt` and dynamic operations to `Dynamic.kt`. Both run without the reflection JAR.
* Keep the documentation under `docs/` runnable as static files. Run `./gradlew site` to assemble the versioned guide and Dokka API under `build/site`. The Documentation workflow deploys this directory to GitHub Pages.

For compiler API differences, split the DevKit version hierarchy and keep the shared IR transformation independent of version checks.

## Checking portable artifacts

After publishing the root fixture, select the same Kotlin version in both commands. Run once per supported compiler. The first step verifies the JVM and KLIB ABI and publishes the catalog variants available on this host. The second runs the [sample](../portable/consumer) against those binaries. Without `-Ppublished` the sample uses the local catalog project.

```sh
./gradlew -p portable -Pcompiler=2.5.0 :catalog:checkKotlinAbi :catalog:publishAllPublicationsToFixtureRepository
./gradlew -p portable -Pcompiler=2.5.0 -Ppublished :consumer:jvmTest :consumer:jsNodeTest :consumer:wasmJsNodeTest
portable/bytecode.sh
```

See the [portable workflow](../.github/workflows/portable.yml) for Linux and Apple targets. `integration/mixed.sh` publishes just the JVM variant into `portable/build/mixed` to test both plugin orders without a Native toolchain.

## Checking performance budgets

Use the `Architecture performance budgets` workflow. It checks out the pre-migration revision and the candidate on the same runner. Choose `all` for JMH, startup and compilation or `builds` for compilation and size alone. The `generic` comparison uses `7ac2e2f`, the pre-change workload for return-type metadata. Choose `cache` for two-argument calls against `7098edc`, immediately before the cache change. It covers 1, 32, 256 and 1,024 receivers across 1, 4 and 16 threads. Both comparisons alternate the first revision in each fork and retain the original JMH files for each engine. Smoke and quick profiles only verify the pipeline.

Use `scope=construction` for cached constructor and method calls and constructor lookup. Use `scope=focus` for member lookup, default calls and property reads on one or 32 receivers. Choose `focusBaseline` in either case. Use `constructors` at `fd3fd64b` after or `prepared` at `f7d13cfa` before the Lite constructor changes, `original` for the pre-migration revision, `control` for the operation control at `90650e89`, `linked` for the baseline before the class-loader cache changes at `a07c3ff4`, `cached` after that change at `00c45b55`, or `reader` at `41a30800` before the named argument binder split. Both scopes interleave original and transformed Full and Lite calls. They skip startup and build times. Run the separate `all` comparison against the pre-migration baseline to assess the budgets.

The standard build comparison rotates all four combinations of revision and engine over 500 classes. Each revision uses its own Gradle daemon and in-process compiler. Five warm-up rounds precede eleven measured rounds of clean builds and single-file edits. The harness checks process identity on every build. Treat clean overhead as incomparable when the larger control median exceeds 1.25 times the smaller one. Inspect the raw trials and code cache logs in the artifact before retrying.

The budget report retains separate +0 B/op rows for JMH GC and ThreadMXBean. Replaying a current report requires the raw per-thread samples, classpaths and matching JMH measurements. Inspect `allocations/summary.md` before attributing a fractional change to the caller. GC estimates include other threads and the caller probe's volatile result store can change JIT decisions. Each probe verifies 4,096 iterations each of an allocation-free store and an escaping array. Look for inlining and GC decisions in `allocations/<revision>-<suite>-<engine>-<operation>.inlining.log`. Only the standard profile launches these extra JVMs. Their samples never enter the estimates.

Local runs use a fresh consumer directory. Keep the fixture repository unchanged throughout the run. The report records dirty state and published JAR hashes, and the exporter rejects local modifications. Run `python3 -m unittest discover -s integration` to test the measurement code without Gradle.

## Extending the measurements

Run `Extended JVM measurements` with `matrix` for calls, receivers and discovery. Select `large` or `passes` separately. The standard runs keep all engines of a workload on the same host. Verify the harness locally with `python3 integration/benchmark_matrix.py --profile smoke` after publishing the fixtures.

* `calls` measures zero to ten explicit arguments, reading a generic type parameter and resuming a suspended method on the caller thread. Only Full and the standard Reflekt adapter expose annotation lookup.
* `receivers` shares prevalidated handles across 1, 4 and 16 workers. Each worker rotates through 1, 32, 256 or 1,024 classes with its own cursor. The direct call is the control. Times are per worker.
* `discovery` returns the 1,024 annotated classes and implementations from the Reflekt catalog. Full and Lite have no matching classpath search.
* `large` compares Full, a full index and one indexed class. Every edit must recompile just the changed file and produce the new result. The in-process compiler heap is 8 GiB for each configuration.
* `passes` disables each compiler optimization individually, verifies the generated bytecode and compares the affected operations against the same control. Generation passes also get shuffled clean builds, one-file edits and fresh JVMs. Use `python3 integration/benchmark_passes.py --profile smoke` to check this harness locally.

## Updating the JVM comparison

Run the `JVM performance` workflow with the `standard` profile and `comparison` suite. Run one suite at a time on the same host. Each warm round shuffles methods, then runs every engine for a method in adjacent single-fork launches. The exporter verifies the order and reconstructs scores and intervals from individual JMH files before replacing the snapshot. It also checks the commit, JVM, CPU, iteration settings and units.

```sh
python3 integration/export_benchmarks.py --run "$RUN_ID"
./gradlew site
```

Check `build/site/performance.html` and `build/site/measurements.json` before committing the snapshot.
