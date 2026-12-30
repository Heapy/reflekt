# Verifying changes

Run the [build and consumer matrix](../README.md#build-and-verify) before submitting changes. Record new dependency failures in [the library bug log](library-bugs.md) with the affected versions, a reproducer and a control.

* Put small compiler regressions under `compiler/src/commonTest/data/box`. Each file defines a `box()` returning `"OK"`. DevKit generates tests for each compiler.
* Run `./gradlew :reflekt-core:collisionTest` on HotSpot 17 to replay cache growth and loader routing when all 1,024 handles have the same identity hash. Only this test process uses forced collisions.
* Test metadata and invocation without a compiler plugin in `core/src/test`. Check the standard adapter in `runtime/src/test` and discovery in `dsl/src/test`.
* Run `python3 -m integration.release.spi --kotlin 2.5.0` after publishing the fixtures. Repeat with `2.4.21`. Compare the clean and incremental JARs, Kotlin reports and task logs in `build/spi-<version>-*/`. Removing the last service must leave identical binaries and source archives. Restoring a public provider must restore its original bytes.
* Run `./gradlew -p testkit test -Pcompiler=2.5.0` for the published plugin, with the same fixture repository. Repeat with `2.4.21`. The external build uses its own Gradle home. Inspect `testkit/build/consumers/*-<version>-*/*.log` for task outcomes and runtime classpaths.
* Exercise packaging, classpath boundaries, bytecode and incremental changes in `integration/check.sh`. The script copies the fixture under `build/consumer-<version>` before editing sources. Add literal calls to `FastPath.kt` and dynamic operations to `Dynamic.kt`. Both run without the reflection JAR.
* Keep the documentation under `docs/` runnable as static files. Run `./gradlew site` to assemble the versioned guide and Dokka API under `build/site`. The Documentation workflow deploys this directory to GitHub Pages.

For compiler API differences, split the DevKit version hierarchy and keep the shared IR transformation independent of version checks.

## Checking a Kotlin preview

With JDK 17 run `python3 integration/compatibility.py local --jdk 17 --kotlin 2.5.20-Beta1`. The non-blocking preview job publishes an extra DevKit target in a disposable checkout, verifies the exact target list, then runs the preview and both stable compilers against that one fixture. Check `build/compat-preview-*/targets.txt` and `publication.log`. The normal publication contains only the stable targets. To test the minimum Gradle consumer, add `--gradle 8.14`.

## Checking coverage by operation

Build the fixture repository and both DevKit inventories. Run each matrix against the corresponding compiler.

```sh
./gradlew publishAllPublicationsToFixtureRepository :reflekt-compiler:operationTable
python3 integration/operation_coverage.py --kotlin 2.4.21
python3 integration/operation_coverage.py --kotlin 2.5.0
```

Open `build/operations-<version>/matrix.json` or the matching `operation-coverage-<version>` CI artifact. Each row links a complete registry signature to a generated test method. Inspect `src/`, the process outputs and the disassemblies next to the matrix. [Examples](../integration/operation_examples.py) exercise each supported signature with a normal and a throwing receiver. The Kotlin and Lite originals run in separate JVMs. DSL queries use explicit answers. Platform-only operations must retain their bytecode and trigger the same diagnostic in REPORT and STRICT.

For a new operation, add an example if the current generator has no suitable binding. Check that the inferred symbol, generated target, documentation entry and observed result agree. Edit the fixture's shared constant to exercise invalidation. The runner compares decisions, results and method bodies after the same edit. Diff `incremental-inventory.txt` and `clean-inventory.txt` for byte changes in providers, invokers, compiled classes, linked directories and services. It then disables all optional transformations and each one in isolation, requiring the same eligibility, diagnostics and results. The Gradle logs must confirm a compiler option change for all three transformed modules. A missing row, test, result or unjustified exemption fails verification.

### Replaying a failure

Unpack the complete failure directory, including `fixture/`, `expected.txt` and `actual.txt`. From the checkout under test run `python3 integration/replay.py /path/to/manifest.json`. Use the recorded revision to reproduce the original failure and run again on the proposed fix. Keep a reduced regression in the suite. Only replay trusted fixtures, as the tests compile and run their sources.

Replay verifies the saved sources, edits, compiler passes and transcripts, then republishes the current checkout to the local fixture repository. A different revision or resolved classpath produces a warning. Stateful and operation failures require the recorded Java, Gradle and Python versions and a matching current fixture. Stateful replay compares the source digests after every edit. Operation replay checks the generated source map, Gradle scripts and bytecode for bytecode or incremental failures. Re-record older failures without this evidence.

All three drivers use the same exit codes. A clean run returns `0`, the same discrepancy returns `1`, a different discrepancy returns `2`, and an inconclusive replay returns `3`. Infrastructure failures and a changed reference after an otherwise successful run are inconclusive. A compiler rejection needs matching failed tasks and source diagnostics. Operation failures must match the failing stage, check, diagnostics and both process transcripts.

Fuzzing warns about toolchain changes and checks the recorded compiler first, then the other supported compiler. A failure confined to the other compiler counts as a different discrepancy. An execution error takes precedence over either discrepancy. The reducer compares named argument sources and event traces while shrinking a case. Each original and reduced input has its own exact transcript.

## Checking provider failures

After publishing the fixtures, run `python3 integration/failure_injection.py --kotlin 2.5.0` and repeat with `2.4.21`. Compare `build/failures-<version>/outcomes.json` with the corresponding CI artifact. Each process has its own modified JAR and logs under its policy name. The application has no Full or Lite runtime.

The compiler knows about the [unknown receiver](../integration/failures/risk/Dynamic.kt). STRICT rejects that site, REPORT identifies exactly the same risk and HYBRID accepts it silently. All three accept the six safe operations. The test then changes service discovery and provider classes after compilation. A missing descriptor yields an empty catalog. A missing listed provider fails discovery. Duplicate descriptors must not register the same provider twice. File failures leave unrelated providers usable. [Executable expectations](../integration/failures/src/main/kotlin/Main.kt) check cause identity, retries, class initialization and isolation of partial data.

## Checking portable artifacts

After publishing the root fixture, select the same Kotlin version in both commands. Run once per supported compiler. The first step verifies the JVM and KLIB ABI and publishes the catalog variants available on this host. The second runs the [sample](../portable/consumer) against those binaries. Without `-Ppublished` the sample uses the local catalog project.

```sh
./gradlew -p portable -Pcompiler=2.5.0 :catalog:checkKotlinAbi :catalog:publishAllPublicationsToFixtureRepository
./gradlew -p portable -Pcompiler=2.5.0 -Ppublished :consumer:jvmTest :consumer:jsNodeTest :consumer:wasmJsNodeTest
portable/bytecode.sh
```

See the [portable workflow](../.github/workflows/portable.yml) for Linux and Apple targets. `integration/mixed.sh` publishes just the JVM variant into `portable/build/mixed` to test both plugin orders without a Native toolchain.

## Checking publication contents

Run `python3 integration/release.py --kotlin 2.5.0` with JDK 17 and repeat with `2.4.21`. On macOS with Xcode pass `--portable` to include every KLIB. This publishes only to local fixture repositories. Inspect `build/release-*/payloads.json` for differing ZIP entries and `original/links.json` for broken guide or Dokka references. The example applications use these publications.

The [release workflow](../.github/workflows/release-verification.yml) defaults to `xcode-27`. If GitHub cannot assign an Apple runner, retry the same commit with `gh workflow run release-verification.yml --ref master -f appleImage=macos-26` while it is still the branch head. Check the host in `toolchain.json`. Both compilers must reproduce the same set of artifacts, including macOS and iOS ARM64 KLIBs. [Intel hosts report a Native error](library-bugs.md#compiler-and-build-tooling) even when Gradle succeeds. Runtime tests on Apple Silicon remain separate.

Use a checkout with full Git history. Before building, the upgrade probe selects the last first-parent revision before the current index format and requires consecutive versions. For an uncommitted format change it uses HEAD. Inspect `build/release-*/migration.json` for the selected revision and versions. The probe checks compiler and core mismatches in both directions. Each runtime must also reject the other producer through service discovery and the linked bootstrap. The aligned builds invoke a method inherited from two published parents before and after rebuilding, then repeat after an incremental edit.

Moving the catalog sources to another checkout reruns the JS, Wasm and Native compiler tasks. Kotlin uses the absolute source prefix to keep checkout paths out of KLIBs. Gradle includes this prefix in the cache key. Applications consuming a published catalog skip these producer tasks.

## Checking performance budgets

### Replaying one candidate

Use the standard profile throughout. Choose `all` with `requireMet=true`, then `metadata`, `memory` and `memory-daemon` in [Architecture performance budgets](../.github/workflows/performance-audit.yml). Run [DEX](../.github/workflows/dex-pair.yml), [JIT](../.github/workflows/jit-evidence.yml), [matrix and large](../.github/workflows/performance-matrix.yml) and [comparison](../.github/workflows/benchmarks.yml) at the same commit. Give each run its own runner. Keep both revisions of each pair on the same host.

Set `sha` to the full commit ID and the other variables to Actions run IDs. Run from that checkout with the matching evidence reader.

```bash
python3 integration/performance_evidence.py --fetch --after "$sha" \
  --packet "build/measurements/$sha" --output "build/reports/performance/$sha" \
  all="$all" metadata="$metadata" memory="$memory" memory-daemon="$daemon" \
  dex="$dex" jit="$jit" matrix="$matrix" large="$large" comparison="$comparison" \
  --require-met
```

Archive the packet with its GitHub receipts before artifact expiry. Omit `--fetch` to replay it offline. The reader checks the workflow, job, commit, ZIP digests and raw observations before writing `assessment.json`, `summary.md` and the individual reports. The `all` run must contain ten budget jobs. Each failed job must have completed its upload before failing at the final gate. Replay must reproduce each decision independently. A passing primary job cannot cover a failed or missing receiver count.

Use the [summary tables](../integration/performance_review.py) to compare one-worker cache decisions with independent JIT, allocation and GC observations for the same engine and receiver count. In `assessment.json`, read `reports.metadata.observations` and `reports.jit.observations` for all shapes. Each Kotlin entry under `reports.memory` and `reports.memory-daemon` keeps separate build measurements in `observations`. Compare unrounded `change95` intervals in each metric’s unit. Process peaks need not coincide. The DEX counts under `reports.dex` are exact.

For primary diagnostics alone, use `--partial primary="$primary"`. To investigate unresolved checks, dispatch fresh strict standard runs at the same SHA. Add `--repeat all="$second"` to replay all ten jobs, or request disjoint scopes such as `--repeat cache="$cache"` and `--repeat handles="$handles"`. Other scopes are `primary`, `adapters`, `focus`, `generic` and `misses`. Use the original baseline for `focus` and set `cumulative=true` for `cache`, `generic` and `misses`. A cache repeat must contain all four receiver counts. Every run needs a distinct ID.

The assessment retains each interval and compares decisions within the same workload. A repeated miss, control drift, a split decision or an inconclusive interval leaves the gate open. Omitting `--require-met` checks the evidence without enforcing the budgets. `--partial` allows fewer suites. `--legacy` reads historical JMH results without complete launch records and RSS archives without timestamps. Missing suites and legacy evidence always fail acceptance. A nonempty Gradle CodeCache warning log invalidates the affected build series at collection and replay.

### Interpreting budgets

Use `scope=startup` for fresh JVMs only. In the standard profile, this study runs 480 pairs per engine and workload. The integrated audit and earlier archives keep 120. Each pair uses a fresh process for each revision. The starting revision alternates and the filesystem cache stays warm. `focusBaseline=names` selects `13ea3610` before the directory lookup change. The process includes JVM startup and shutdown. The 5% budget applies to first use inside the JVM.

Since protocol 7 the receiver and private handle suites run a second JVM per JMH fork on each revision, reversing their order. The driver invokes the same application JAR and records allocated bytes on every caller thread. Require a zero-byte primitive store and a positive allocation control per worker. Replay checks the worker IDs, batch sizes, application digest and probe bytecode before averaging within a fork. Older archives remain readable. Without caller samples, `budget-status.json` reports `missing caller allocation` and `--require-met` fails.

Both the caller and JMH GC budgets must pass. If GC misses while every paired single-worker caller reports zero bytes, inspect `allocationDiagnostics`. It estimates process B/s from each fork’s mean B/op and ns/op. A change interval covering zero is consistent with a fixed background rate. Both +0 B/op limits still apply.

For standard `handles`, `cache-*` and `typed-invoke` archives, cross-check that estimate against JMH 1.37’s raw `gc.alloc.rate` in the same run. This command reads the raw forks and caller trials without writing a verdict.

```sh
python3 integration/gc_rates.py "$DIR" --scope handles --before "$BASE_SHA" --after "$HEAD_SHA"
```

`profilerBps` converts JMH’s MB/sec to B/s using 1,048,576 bytes per MB. The profiler measures a wider interval than the timed call. Its rate and GC B/op share the byte counter. When the matching Full or Lite control also has zero caller bytes in every trial, `constantRateScaleBop` multiplies its baseline B/s by the target’s latency change in seconds within each JVM pair. Compare this scale with `gcBop.change`. Each 95% interval uses paired fork means. Agreement cannot identify which thread allocated or distinguish a fixed cost per iteration from a constant rate at one iteration duration. Both budgets use the original samples.

Every budgeted selection emits `budget-status.json`. An `all` run needs ten artifacts. Check the combined workload, adapter builds, focused calls, four receiver counts, unindexed lookups, generic types and private handles. Each pair runs on one machine. Private handles require `ab723b11` because the original runtime lacks this path. The other nine compare with `b3aed5fc`. For standalone cache, generic or misses runs, set `cumulative` to select this same original reference. By default a successful workflow means the measurements were collected and validated. Select `requireMet` to replay the evidence after upload and fail the workflow on any unmet budget in that scope. For acceptance, replay the unpacked artifact with the original revisions and require every measured budget to pass.

```bash
python3 integration/compare_budgets.py "$RESULTS" --before "$BASELINE" --after "$CANDIDATE" \
  --profile standard --output build/replayed --require-met
```

For a partial run, pass `--builds-only`, `--adapter-builds` or `--selection lookup` (substitute the actual selection, such as `cache-32`). Check the scope before using the result. Uncertain intervals, previews and missing evidence never count as a pass. The command writes the report and the list of blockers before exiting with an error for an unmet budget.

Use the `Architecture performance budgets` workflow. It checks out the pre-migration revision and the candidate on the same runner. Choose `all` for ten artifacts. The main comparison covers JMH, startup and builds. Separate jobs compare optional adapter builds, focused calls, generic metadata, fallback misses, typed handles and four cache sizes. The handles job uses `ab723b11` because those fixtures postdate the original architecture. Each job interleaves its own controls and both revisions on one machine. Check all ten reports. Run the separate typed invocation and argument array workloads as well. Choose `builds` for compilation and size alone. The `generic` comparison uses `7ac2e2f`, the pre-change workload for return-type metadata. Choose `cache` for two-argument calls against `7098edc`, immediately before the cache change. It covers 1, 32, 256 and 1,024 receivers across 1, 4 and 16 threads. Both comparisons alternate the first revision in each fork and retain the original JMH files for each engine. Smoke and quick profiles only verify the pipeline.

Paired runtime protocol 4 alternates the first revision equally for every warm method. A standard run uses four JVM pairs in the main comparison and twelve for each cache, focus, construction, lookup or defaults selection. Misses use protocol 5, which adds two platform cases. Replays use the recorded protocol.

For `cache`, `generic` or `misses`, select `cumulative` to compare with the original `b3aed5fc` architecture. Those fixtures postdate the baseline. The runner checks the common workload, copies only the missing fixture source sets to a temporary consumer and verifies the resulting sources, JMH drivers, unchanged controls and external classpaths. For `misses`, removing Full on the old revision or its provider on the candidate must expose the expected call stack. Leave `cumulative` off to isolate each change against its own reference. The isolated `misses` comparison allows only the core JAR to differ from `ab723b11`. Rebase this control when the compiler or adapters change.

Use `scope=construction` for cached constructor and method calls and constructor lookup. Use `scope=focus` for member lookup, default calls and property reads on one or 32 receivers. Choose `focusBaseline` in either case. Use `constructors` at `fd3fd64b` after or `prepared` at `f7d13cfa` before the Lite constructor changes, `original` for the pre-migration revision, `control` for the operation control at `90650e89`, `linked` for the baseline before the class-loader cache changes at `a07c3ff4`, `cached` after that change at `00c45b55`, `reader` at `41a30800` before the named argument binder split, `typed` at `b371dd43` before specializing local reads, `binding` at `94b2c7b1` before shortening the named binder, `bridges` at `9bdcfc67` before removing synthetic dispatch defaults, or `keys` at `249cc7ec` before comparing Lite parameter positions first. Both scopes interleave original and transformed Full and Lite calls. They skip startup and build times. Run the separate `all` comparison against the pre-migration baseline to assess the budgets.

Select `scope=typed-invoke` to compare `Function2.invoke` with `9f576977`, the parent of `e92c25f7`. Setup resolves and casts each method once. The timed loop calls one `Sample` or rotates through 32 distinct classes. Standard uses twelve JVM pairs per shape and engine, with Full as the control. Replay with `--selection typed-invoke`. JMH GC and caller-thread allocations each have a +0 B/op budget. Run `benchmark_runtime_pair.py --typed-invoke --check` with the usual baseline and output paths to verify bytecode, handle classes and results without measuring.

Use `Paired heterogeneous member lookup` for class collisions. The `both` comparison measures against the original architecture and against a candidate with only the local 128-slot cache removed. Choose `checkOnly` to validate bytecode, fixed controls, lookup results and slot occupancy without timing.

The standard build comparison rotates all four combinations of revision and engine over 500 classes in 12 daemon pairs. The adapter workload rotates all ten combinations in ten pairs. Every pair uses fresh consumer trees and two unique Gradle daemons. Build protocols 2 and 3 check these counts during replay. Earlier archives and preview profiles have three pairs. Five warm-up rounds precede eleven measured rounds of clean builds and single-file edits per pair. The harness requires an in-process compiler of the requested version, the full clean source inventory, then only `Sample.kt`. Check the recorded PIDs, raw trials and code cache logs if a pair fails the [control checks](architecture.md#performance-gates).

Build protocol 3 also records Gradle finish events from the same daemon. Replay checks task order and outcomes, including an index task that is up to date after a body edit. It verifies the compile task against the Kotlin build report. The −30% budget still applies to clean Kotlin overhead. The monitor rows show total Gradle process overhead, overhead outside `compileKotlin` and the duration of `indexReflekt` for clean and edited builds. Process time includes startup, configuration, other tasks and shutdown. For each daemon, subtract the control median from the indexed median. The index task has no counterpart in the control. Earlier archives retain their original rows.

The standalone scale run shuffles class counts and assigns a fresh Gradle daemon to each size. Each daemon runs five excluded clean/edit pairs per engine before sampling. The exporter checks the order, task times, PID and matching code cache log, including warm-ups. Keep the full `build/scale-results` tree together. To check the harness after publishing fixtures locally, use `python3 integration/benchmark_scale.py --classes 1 3 --engines reflekt --warmups 1 --repeats 1 --cold 1`. Only the standard run can update the site. Earlier curves used one excluded pair per engine and may include warm-up across sizes.

Select `handles` to compare private function and property lookups against `ab723b11`. This workload returns each lookup result to JMH so it escapes. Two separate trials invoke cached handles with access enabled. Setup verifies denial before a grant, the result after it, denial after revocation and the selected implementation on all five engines.

The separate `adapters` scope rotates ten combinations on the same schedule. It compares minimal Reflekt and Reflekt with fallback to Full, and the Lite adapter to Lite. Both control JARs must be identical across revisions. The report separates application, compressed index, Reflekt libraries and third-party runtime sizes. Use `benchmark_pair.py --adapters` to collect and `compare_budgets.py --adapter-builds` to replay. The two-engine scope cannot satisfy this check.

Use `Paired Kotlin and Java callable arrays` with `suite=arity` for ordinary Kotlin `KCallable.call` with 0–10 arguments. The benchmark checks the emitted array, boxed inputs and call route before measuring Reflekt, Full, Lite and the Lite adapter. The two shards use 12 pairs of JVMs per case. Download both `arity-*-standard` artifacts into one directory and run `python3 integration/compare_budgets.py DIR --arity --before BASE_SHA --after HEAD_SHA --profile standard`. Use the full commit IDs from the run.

Select `suite=bodies` to compare constructors taking 4 or 10 arguments and methods taking 3 explicit arguments plus the receiver. Only `Default3` declares a default. Only `Checked3` uses a checked body in the candidate. Before measurement the harness verifies bytecode, checks the generated flag and passes an invalid final argument to identify the validation site. The `java` shard reuses an array and `kotlin` creates a fresh one. Replay both `bodies-*-standard` artifacts with `--bodies` in place of `--arity`.

Select `suite=borrowed` for pre-resolved Java calls that reuse a single `Object[]`. Replay the four `borrowed-*-standard` artifacts with `--borrowed`. The four shards cover 0–10 value arguments, bounds, nulls, numeric widening and varargs. Each pair shares a runner. The original implementation fails the two Short conversions for each Reflekt adapter, so replay verifies those four failures separately. The other 42 comparisons each have three budgets for time, total allocation and caller allocation. Use `checkOnly` to verify setup without taking measurements.

```bash
gh run download "$RUN_ID" -p 'borrowed-*-standard' -D evidence
python3 integration/compare_budgets.py evidence --borrowed --profile standard \
  --before b3aed5fc5fbef38a8e649a47406a275f5816a08d --after "$CANDIDATE_SHA" --require-met
```

The budget report retains separate +0 B/op rows for JMH GC and ThreadMXBean. Replaying a current report requires the raw per-thread samples, classpaths and matching JMH measurements. Inspect `allocations/summary.md` before attributing a fractional change to the caller. GC estimates include other threads and the caller probe's volatile result store can change JIT decisions. Each probe verifies 4,096 iterations each of an allocation-free store and an escaping array. Look for inlining and GC decisions in `allocations/<revision>-<suite>-<engine>-<operation>.inlining.log`. Only the standard profile launches these extra JVMs. Their samples never enter the estimates.

Local runs use a fresh consumer directory. Keep the fixture repository unchanged throughout the run. The report records dirty state and published JAR hashes, and the exporter rejects local modifications. Run `python3 -m unittest discover -s integration` to test the measurement code without Gradle.

### Allocation sites in verified bytecode

`python3 integration/verify_bytecode.py --kotlin 2.5.0` checks synthetic classes by source file, the ASM allocation sites and a JMH driver for each packaged STRICT and REPORT application. This command checks discovery and runs setup without measuring performance.

Use `python3 integration/allocation_diagnostics.py results/allocations` to replay the standard allocation diagnostics in a downloaded `budgets-all-standard` artifact. The 32 untimed JVMs record the classpath, receiver, handle and generated body classes alongside HotSpot inlining and G1 events. The counts distinguish one adapter class wrapping many targets from many adapter classes. Inspect the call site before drawing conclusions about dispatch.

Select `suite=bytecode` in **JVM performance** or add `--hot-profile standard` to collect JMH GC samples. Each fork verifies the classpath digest in its parameters. ASM follows the generated average-time loop to the checked method. Static sites describe the method body. Measured bytes include callees and reflect JIT escape analysis. Inspect the raw forks alongside the 95% intervals in `summary.md`.

Replay the unpacked artifact with `python3 integration/verify_bytecode.py --kotlin 2.5.0 --hot-profile standard --replay-hot build/bytecode-2.5.0`. Use the recorded compiler and profile. Replay rescans the packaged classes and checks the raw measurements without running JMH.

### First access and retained metadata

Select `metadata` in `Architecture performance budgets`. To test the harness locally, publish fixtures in both checkouts and run `python3 integration/metadata_profile.py --baseline ../before --profile smoke --output build/profile`. Use `standard` on an isolated host for comparisons.

For each catalog shape, `artifacts` records the Kotlin report’s file list and reason for both a clean build and a single `Sample.kt` body edit. The edit must recompile only that file and produce a different JAR. Runtime probes use a verified copy of the clean JAR. Setup times are single observations. Use repeated paired builds for timing decisions.

The standard run varies the catalog from 32 to 1,024 classes and the class width from one to 64 methods. Compare the same number of touched classes within each shape. Twelve paired rounds measure first and repeated access in fresh JVMs. Class loading, process startup and functional checks are outside the timed interval. Six separate pairs measure live heap changes across full collections. Inspect `measurements.json`, the compressed histograms and the GC logs. The number of opened provider files must match the live type entries and touched classes. The fixture generates one provider per class. Filesystem caches are uncontrolled.

Memory forks also sample HotSpot’s used Metaspace and Compressed Class Space after each inspection. They include all JVM classes loaded between snapshots, including the libraries’ own initialization. Class space is included in Metaspace. Report each delta separately. These snapshots exclude other native allocations.

Run `python3 integration/metadata_profile.py --replay build/profile --after "$(git rev-parse HEAD)"` from the measured checkout. Replay rebuilds the source inventory, checks the JVM configuration, observer, dependency hashes, clean and edited JAR identities, then verifies each histogram, timer, GC log and the summary. Process duration comes from the launcher. Older archives without pool observations support a limited replay with `--heap-only` and no revision pin.

### Compiler memory

Select `memory` in the same workflow. Use clean checkouts of the original architecture and the candidate, publish fixtures in each and choose an unused output directory.

```sh
python3 integration/compiler_memory.py --baseline ../before --profile smoke --kotlin 2.5.0 --output build/probe
python3 integration/memory_evidence.py --replay build/probe --profile smoke --kotlin 2.5.0 --after "$(git rev-parse HEAD)"
```

For downloaded evidence, use the candidate checkout and pass the run's full commit ID, profile and Kotlin subdirectory. Add `--isolate-compiler` to both commands for `memory-daemon`. Replay verifies each task's input set, Kotlin report, process identity, RSS readings and GC log range before recomputing the paired intervals. The retained-heap probe forces a collection after sampling. Its collection count and time are excluded from the task deltas.

The standard comparison pairs six rounds on each Kotlin version with 1,000 classes. Each condition starts a fresh Gradle JVM, compiles all sources and edits one file in the same daemon. The Kotlin build report must confirm the in-process strategy and list exactly the expected files. Inspect `rss-bytes.json` for current RSS samples and `probe/` for heap and non-heap readings before compilation, after compilation and after a confirmed full GC. The peak is the largest observed RSS for the combined process. Shorter spikes may fall between samples. These runs cannot establish compile time.

Each process needs at least three timestamped samples. Collection and replay reject gaps above 50 ms on Linux and 125 ms on macOS, where each poll starts `ps`. Inspect `maxGapNs` and `peakAgeNs` for the largest interval and the time from the last peak reading to the final sample.

Select `memory-daemon` or add `--isolate-compiler` to sample a separate Kotlin daemon. Each condition gets an isolated daemon directory. The clean and edited builds must share both processes. Check `compiler-rss-bytes.json` alongside the compiler GC log, port and JVM options. The daemon reports emitted sources for the module and classes, which must match the clean inventory or the single edit. Sampling starts when the compiler opens its log. Gradle heap readings exclude the Kotlin daemon. The two RSS peaks can occur at different times and include shared pages, so keep them separate.

The original monolith requests Kotlin 2.5.0 even for older applications. For this comparison only, the probe pins the application's stdlib and Full dependencies to the selected compiler version on both revisions. It checks the resulting compiler arguments, runtime classpath and program output. Normal consumer and compatibility tests run without this pin.

## Extending the measurements

Run `Extended JVM measurements` with `matrix` for calls, receivers and discovery. Select `large` or `passes` separately. The standard runs keep all engines of a workload on the same host. Verify the harness locally with `python3 integration/benchmark_matrix.py --profile smoke` after publishing the fixtures.

Replay the complete standard matrix with `python3 integration/matrix_evidence.py --replay build/matrix-standard --after "$(git rev-parse HEAD)"`. It checks launch arguments, classpaths, bytecode, receiver order, every JMH fork and the summary. Use `--legacy` only for archives without recorded commands and JARs. The matrix compares engines on one revision.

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
