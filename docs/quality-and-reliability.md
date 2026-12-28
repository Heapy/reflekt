# Reflekt Quality & Reliability

[Milestone](https://github.com/Heapy/reflekt/milestone/2) following [Architecture 2.0](architecture.md). For every supported program, preserve observable Kotlin behavior across optimization settings, compilation histories and valid class-loading orders.

Run the [fast checks](#local-verification) for the affected area. The [K2 matrix](../.github/workflows/gradle-build.yml) exercises integrated changes. The [nightly workflow](../.github/workflows/quality.yml) expands the inputs, tests publication races and applies mutations. The [release rehearsal](../.github/workflows/release-verification.yml) uses local repositories only. Check an item off once its failure mode has been demonstrated, the check runs in CI and a contributor can reproduce a failure locally.

## First five investments

1. [Differential fuzzing](#1-differential-fuzzing) to find semantic differences and reduce them to small programs.
2. [Stateful incremental testing](#4-stateful-incremental-testing) to expose stale results after edits.
3. [Operation coverage](#15-operation-coverage) to make missing tests visible on every change.
4. [Mutation testing](#3-mutation-testing) to verify that the tests detect realistic defects.
5. [Gradle TestKit](#5-gradle-testkit) to verify build caching, relocation and invalidation.

### Local verification

Use JDK 17. Run `./gradlew publishAllPublicationsToFixtureRepository` once after compiler or runtime changes. These commands exercise one compiler. Repeat with `2.4.21` for changes to shared semantics or compiler integration.

| Area | Command |
|---|---|
| Full and Lite | `python3 integration/fuzz.py --kotlin 2.5.0 --seed 731 --count 6` |
| JVM type relations | `./gradlew -p integration/compiler_mutation typeRelationInputs && python3 integration/type_relations.py --kotlin 2.5.0` |
| Metamorphic invariants | `python3 integration/metamorphic.py --kotlin 2.5.0` |
| Incremental history | `python3 integration/stateful.py --kotlin 2.5.0 --seed 2501 --edits 22` |
| Missing provider control | `python3 integration/stateful.py --kotlin 2.5.0 --prove` |
| Registry | [Operation coverage and replay](contributing.md#checking-coverage-by-operation) |
| Mutation controls | [PIT and seeded faults](../integration/mutation/README.md) · [Compiler campaign](../integration/compiler_mutation/README.md) · [Independent observations](../integration/component_oracles/README.md) |
| TestKit | `./gradlew -p testkit test -Pcompiler=2.5.0` |
| Concurrency and memory | [Stress scenarios and diagnostics](../integration/concurrency/README.md) |
| Bytecode and IR | `python3 integration/verify_bytecode.py --kotlin 2.5.0` · [Golden decisions](../integration/bytecode/golden.json) |
| Platform pairs | `python3 integration/compatibility.py plan` · [Kotlin preview](contributing.md#checking-a-kotlin-preview) |
| Published consumers | [Build, inspect and reproduce the local artifacts](contributing.md#checking-publication-contents) |

Run `python3 integration/replay.py PATH/manifest.json` on a saved failure. Preserve the manifest, original and reduced sources, expected and actual output, seed, ordered edits, classpath and toolchain. A reducer must reproduce the same failure on the same input before removing unrelated declarations or edits. Keep the minimized reproducer as a regression test.

## P0 · Compiler correctness

### 1. Differential fuzzing

The pull request suite compares the same six programs on both targets in eight pass configurations. Each nightly target partitions 2,048 ordinals across four jobs. The [reference transcript](../integration/fuzz/reference.json) pins the input digest and both observed outputs for known [library defects](library-bugs.md).

To audit a completed run, use its checkout and download all ten seed archives without merging them. The [offline verifier](../integration/generated_matrix.py) checks the commit in each fuzz plan, execution log and reducer manifest against the requested SHA. It reconstructs observation counts from the Kotlin sources, replays build reports and ZIP inventories, and checks the deliberately retained provider against the previous bytecode.

```sh
gh run download "$RUN" --pattern "seed-$SEED-*" --dir build/generated-reports
python3 integration/generated_matrix.py --input build/generated-reports --seed "$SEED" --revision "$(git rev-parse HEAD)"
```

The [seed 2026362 run](https://github.com/Heapy/reflekt/actions/runs/52241884539) matched 156,984 observations per Kotlin version across all 2,048 programs. The eight batch manifests cover every ordinal exactly once per version. A separate injected binding error reduced a 33-argument call to the single offending parameter, `p31`. See [replay](contributing.md#replaying-a-failure) for the exit codes.

- [x] Extend the [deterministic generator](../integration/generate.py) with seeded generation of thousands of well-typed programs. Keep the existing cross product as a fast regression suite.
- [x] Run identical inputs in isolated processes against Full and, for applicable operations, Lite. Compare each original API with its transformed equivalent. Run Reflekt with all passes enabled, all disabled and each disabled individually.
- [x] Compare return values, exception types and causes, side effects, evaluation order and invocation counts. Preserve meaningful collection ordering. Normalize only unspecified differences.
- [x] Minimize failures by removing declarations, arguments and type complexity while preserving compilation and the same mismatch. Replay the reduced fixture on both supported compiler targets.

| Generated cases | Defects to expose |
|---|---|
| Inheritance depth 1–10, interfaces, overrides and overloads | Missing members, wrong declaration or JVM signature |
| Generic bounds, variance, projections, nullable types and stars | Incorrect substitution or subtype relations |
| Nested, inner and value classes | Wrong outer receiver, boxing or mangling |
| Defaults, varargs and explicit nulls | Confusing omission with null, wrong default masks at 31/32/33 and 63/64/65 parameters |
| Suspend calls, bound references and throwing expressions | Double evaluation, misplaced continuation or lost exception |
| Visibility, delegated properties and annotations | Access leakage, wrong delegate, retention or use-site target |

The [type matrix](../integration/type_relations.py) compares all 866,761 ordered pairs of 931 JVM types. It runs Full, direct core and both lowered directions without a fallback provider. The test checks the exact signatures, source locations and bytecode. A foreign class with no index exercises the unknown result separately. Reversing the arguments to `indexedIsSupertypeOf` breaks the lowered program on `String` and `String?` while the other two programs still agree.

Record [reference-library discrepancies](library-bugs.md) by exact version, fixture and expected result. Fail if an exception stops matching. Never suppress a whole operation for one discrepancy.

### 2. Metamorphic testing

Each version passed 232 [invariant checks](../integration/metamorphic.py) across eight configurations. The [bytecode check](../integration/metamorphic_bytecode.py) verifies the six passes at specific executed calls. Compilation reports and Kotlin module names prevent a second copy of the enabled JAR from passing as a disabled build. Arbitrary generated programs need not trigger every optimization.

- [x] For pure functions, positional calls agree with equivalent named calls using all required arguments.
- [x] Bound calls agree with unbound calls supplied the same receiver.
- [x] Subtyping is reflexive and transitive for supported types. Subtype and supertype checks agree in opposite directions.
- [x] Declared members appear in the corresponding complete member collection. Equal callable references have equal hash codes.
- [x] Disabling any optional transformation preserves results and evaluation traces. Include throwing receivers and arguments that make ordering observable.

### 3. Mutation testing

The [Linux PIT run](https://github.com/Heapy/reflekt/actions/runs/52263973267) at `c592af10` killed 1,859 of 2,061 core mutations (90.2%). The denominator includes 155 survivors, 32 uncovered sites and 15 timeouts. No equivalent mutations were excluded. Type relations reached 311/323, binding 131/133 and resolution 294/307. See `mutants-pit` for locations. Named tests caught all 15 seeded faults across core (4), compiler (5) and optional passes (6). The [artifact guide](../integration/mutation/README.md#reading-the-evidence) explains the separate outcome files and review requirements. The compiler has its own [calibration](#compiler-calibration).

The [owner initialization tests](../core/src/test/kotlin/io/heapy/reflekt/InvocationOwnerTest.kt) use a fresh class loader for each scenario. In a separate focused run, the tests detected all six previously missed faults in owner initialization. This does not change the recorded full score.

- [x] Pilot PIT on JVM code where mutations map reliably to source. Add targeted compiler mutations for transformations that bytecode mutation misses.
- [x] Invert a modifier, remove an access or nullability check, swap two arguments, omit an incremental lookup, resolve the first overload and evaluate a receiver twice. Each seeded defect must fail a named test.
- [x] Publish surviving mutants with code locations. Report killed, survived, uncovered, timed-out and reviewed equivalent mutants separately. Require a reason for each exclusion.

| Area | Minimum mutation score |
|---|---:|
| Core overall | 90% |
| Type system and argument binding, each | 95% |
| Resolution | 90% |
| Compiler transformations | 85% |

PIT enforces all four JVM thresholds on exact counts. A scope without applicable mutants fails. Uncovered and timed-out cases stay in the denominator. The [calibration run](https://github.com/Heapy/reflekt/actions/runs/52277885890) scored 1,889/2,111 (89.5%) and passed under the earlier reporting-only policy. Replaying its archive now fails the core gate. With accessor and bound parameter tests at `bd9e7a23`, local PIT on JDK 17 reached 1,912/2,115 (90.4%), including 32 uncovered sites and 15 timeouts. Compiler campaigns assess their own denominator separately.

#### Compiler calibration

The [46-input campaign](https://github.com/Heapy/reflekt/actions/runs/52195831063) at [`688acc77`](https://github.com/Heapy/reflekt/tree/688acc77743edaf3d9741c999e1b4be009a5a620) failed the 85% gate. Of 2,633 mutation sites, 384 changed an application result and 171 changed a public report on both K2 versions. The score was 555/2,633. Crashes, timeouts, unstable runs and changes in a private trace earned no credit.

A [Linux replay](https://github.com/Heapy/reflekt/actions/runs/52221388199) checked the last unused input for 109 sites. It found 9 new witnesses, 94 sites with no witness and 6 unresolved cases. The original score stays fixed. Even with perfect detection on all other sites, 89 had no common input, 261 already exhausted their inputs and 94 exhausted them in the replay. That leaves at most 2,189. Returning all 18 ambiguous earlier cases raises the upper bound to 2,207, below the required 2,239.

This bound applies only to that compiler and those inputs. New fixtures or a different compiler require fresh controls and a complete rescore. Reproduce the [original plan](https://github.com/Heapy/reflekt/blob/688acc77743edaf3d9741c999e1b4be009a5a620/.github/workflows/compiler-profiles.yml) and [remaining input selection](https://github.com/Heapy/reflekt/blob/7bd4ff8797d39d57e5440fc95fbb143a931c9b0d/.github/workflows/last-paired.yml) from the respective revisions. The archived results are `paired-input-evidence` and `last-paired-evidence`.

A [71-input campaign](https://github.com/Heapy/reflekt/actions/runs/52226548993) at [`1b078c70`](https://github.com/Heapy/reflekt/tree/1b078c7092f43390899c56fd7c44eee9119b03de) scored 850/3,036 (28.0%). The original grader across all 48 shards reported 539 application changes and 311 public report changes on both compilers. Of the rest, 217 sites had no common input, 279 exhausted all inputs, 1,690 had unused inputs. Four of those 1,690 also hit harness errors or a timeout. Counting every unresolved site once gives at most 2,540 of the required 2,581. New fixtures need a full rescore. A [receiver-type fixture](../integration/compiler_oracles/ReceiverTypes.kt) detected 20 of 44 selected historical mutations by changing an application result on both K2 versions. It left 16 survivors, five compilation failures and three sites without paired coverage. Targeted results do not change the campaign score.

An independent replay of all 2,819 reached sites found one false positive among the 539 application credits. At `574ff692e2ea86ff60d0cbbf` (shard 10), the only witness was a different exception wrapped by `method.targetFailure`. Both compilers reproduced the changed cause in marked, uninstrumented and isolated execution. The original score above is historical. The [grader](../integration/compiler_mutation/evidence.py) now distinguishes that cause from a normal return and from receiver side effects. Any remaining profiles at that site require a fresh campaign.

## P0 · Build correctness

### 4. Stateful incremental testing

The [runner](../integration/stateful.py) checks 22 edits per pull request and 100 per nightly history. Keep the failure evidence under `build/stateful-*/`. A successful recovery must match a fresh build including the provider inventory and bytecode. The [invalidation oracle](../integration/stateful/oracle.py) checks the source set independently.

The [100-edit histories](https://github.com/Heapy/reflekt/actions/runs/52241884539) for seed 2026362 each had 92 successful builds including the baseline, nine expected failures and nine recoveries. Offline replay of both archives reproduced all 202 invalidation and class inventories. The stale-provider control failed and reduced to an addition followed by deletion.

- [x] Extend the [consumer checks](../integration/check.sh) and [dependency replacement tests](../integration/dependency-update.sh) with 20–100 seeded edits per sequence.
- [x] Add, rename, move and delete declarations. Change packages, annotations, supertypes, generic arguments, visibility and constructors. Replace, remove and restore dependencies. Revert changes and recover from failed compilations.
- [x] After every edit, compare the incremental project with a clean build of the same sources in a separate directory. Disable the build cache for this comparison.
- [x] Compare execution, diagnostics, provider inventory, invokers and normalized bytecode. Retain raw diffs. Ignore only documented, nonsemantic debug attributes. Verify that deleted providers disappear.
- [x] Check the incremental compiler report against the expected invalidation set. Reduce a failing edit sequence to the shortest reproducible prefix and remove unrelated edits.

### 5. Gradle TestKit

[ConsumerBuildTest](../testkit/src/test/kotlin/ConsumerBuildTest.kt) runs a composite and a multi-module project against the local publications. [PublishedAdaptersTest](../testkit/src/test/kotlin/PublishedAdaptersTest.kt) changes plugin settings and adapter combinations. The JVM outputs must relocate from cache. The [KLIB source prefix](contributing.md#checking-publication-contents) is a path-sensitive Kotlin compiler input, so moving a JS checkout recompiles it and the test checks that the original path is absent.

The [TestKit jobs](https://github.com/Heapy/reflekt/actions/runs/52241854129) passed on both supported versions. The offline control adds a source, and the relocation control changes selection after the cache hit. Settings tests check the changed application result or compiler diagnostic.

| Scenario | Acceptance check |
|---|---|
| Identical build | Eligible tasks are `UP-TO-DATE` |
| Clean outputs with a warm build cache | Cacheable tasks restore `FROM-CACHE` |
| Configuration cache | Second run reuses configuration without reported problems |
| Relocated checkout | Cache hits survive a directory change and generated outputs contain no original checkout path |
| Parallel, composite and multi-module builds | Same index and discovery results, no duplicate providers or unnecessary consumer recompilation |
| Offline build after dependency resolution | Successful build without network access |
| Changed Reflekt settings | Affected tasks rerun and the new mode, selection or pass settings take effect |

- [x] Exercise every row with a negative control that changes a real task input. Verify the consumer sees the change.

## P0 · Runtime reliability

[Run the concurrency and retention checks](../integration/concurrency/README.md) to reproduce the runtime CI jobs, including the deliberate retention controls.

### 6. Concurrency

The [core stress job](https://github.com/Heapy/reflekt/actions/runs/52241884539) ran 44 Lincheck scenarios, four JCStress publication tests and 64 cycles each of re-entry and retry. The current run includes a fifth publication test for retained handles. `jcstress_outcomes` records each legal result separately, including zero counts. A missing test, an empty sample or a forbidden result fails the run. The same grant and cache actors also run in both controlled orders. All four before/after witnesses are mandatory even when a free-running fork happens to observe only one ordering.

- [x] Use Lincheck for stateful cache operations and JCStress for publication and visibility where applicable. Keep deterministic barrier-based integration tests for class loading.
- [x] Race first access, lookup, eviction and loader disposal. No thread may observe incomplete metadata or a callable from another registry.
- [x] Race access changes on equal but distinct handles. Verify isolation of permissions and document the semantics for a shared handle.
- [x] Exercise cyclic initialization, failed lazy initialization, coroutine cancellation and concurrent resumption. Assert bounded completion, documented retry behavior and exactly one terminal outcome. Capture thread dumps on timeout.

### 7. Memory retention

The [Kotlin 2.5.0 consumer run](https://github.com/Heapy/reflekt/actions/runs/52241884539) reported 9,368 bytes of median heap growth over 20 batches and completed both deliberate retention checks. Local runs on both K2 versions also exercise retained Lite references. The artifact includes counts and heap samples in `summary.json`.

Current probes count queue deliveries for receivers, loaders and their `payload.Owner` classes. Each negative control must fail on the selected reference alone and reclaim it after releasing its handle. A JVM-wide class-unload counter corroborates the queue evidence. It cannot identify individual payloads.

The heap check compares medians of windows 6–10 and 16–20. Its 512 KiB limit spans 500 loaders and 500,000 receivers. Growth at every post-warmup observation also requires investigation. A pass cannot exclude smaller, irregular leaks or attribute growth to a particular class.

- [x] Start with a separate JVM using `-Xmx64m -XX:MaxMetaspaceSize=96m`. Repeatedly load and release 1,000 class loaders and create one million bound references in batches.
- [x] Include private access, generic substitutions and Lite adapters. Track receivers and loaders with weak references and a `ReferenceQueue`. Retain a positive control deliberately.
- [x] Verify reclamation under bounded memory pressure and a stable retained heap after warm-up. Avoid assertions that require one GC request to collect a specific object. Capture JFR and heap diagnostics on reproducible failures.

### 8. Failure injection

[Reproduce](contributing.md#checking-provider-failures) · [CI results](https://github.com/Heapy/reflekt/actions/runs/52066946746)

On each K2 target, 11 scenarios run in separate JVMs under each of three policies. Removing the injected provider from the failed-registration case makes the expected `LinkageError` disappear and the test fails. [Core tests](../core/src/test/kotlin/io/heapy/reflekt/IndexPublicationTest.kt) also hold onto the failed registration sink and check that it cannot expose or retain a partial entry.

- [x] Cover missing and duplicate providers, incompatible formats, partially updated JARs, missing optional types, failed registration, throwing static initializers and recursive resolution.
- [x] For each fixture specify which failures are knowable at compile time. Assert the corresponding HYBRID, STRICT and REPORT decisions separately from runtime behavior.
- [x] Verify unrelated declarations remain usable where isolation is promised. Preserve the original failure cause and prevent publication of partial entries.

## P1 · Generated code

### 9. Structural bytecode verification

The [verification driver](../integration/verify_bytecode.py) checked 25 STRICT and 41 REPORT classes per compiler, including 19 and 33 synthetic classes respectively. Both [stress jobs](https://github.com/Heapy/reflekt/actions/runs/52241854129) passed the method and constant-pool checks. A missing frame and a wrong frame each failed verification locally.

The [packaged JMH run](https://github.com/Heapy/reflekt/actions/runs/52261380047) at `6e98bcef` covered nine methods per K2 target. Replaying the archived classpaths reproduced the ASM and JMH reports. The three dynamic paths each contained one argument array and one boxing site. On both versions the GC profiler measured 32 B/op for `findAndConstruct` and 16 B/op for `findAndInvoke` and `liteInvoke`. The three static paths in each mode had no allocation sites and measured below 0.000004 B/op. These are whole-call measurements. ASM counts alone cannot determine what the JIT eliminated.

- [x] Add ASM `CheckClassAdapter` and run packaged consumers with `-Xverify:all`. Inspect descriptors, generic signatures, generated methods, synthetic classes and bootstrap method handles.
- [x] Scan supported STRICT fixtures for unexpected reflection calls and runtime artifacts for compiler API references. Keep an explicit allowlist for legitimate stdlib operations.
- [x] Check allocation sites in designated hot paths and confirm their runtime cost with JMH. Track synthetic classes per fixture.
- [x] Extend [large-class tests](../integration/stress.py) with proposed early warnings at 48 KiB of bytecode per generated method and 50,000 constant-pool entries per class. Test both sides of each partition boundary.

### 10. IR and bytecode golden tests

The [goldens](../integration/bytecode/golden.json) and [verifier](../integration/golden.py) keep JVM and IR expectations together. Both versions passed the packaged programs after the invocation and reference changes. Replacing the receiver load or dropping the access check must fail.

- [x] For representative transformations keep the source, normalized IR fragment, bytecode assertions and expected coverage decision together.
- [x] Assert semantic properties such as one receiver evaluation, direct invocation and absence of runtime filtering. Normalize compiler-generated names and offsets. Keep version-specific expectations small and reviewed.

## P1 · Real consumers and compatibility

### 11. Ecosystem fixtures

[K2 verification](https://github.com/Heapy/reflekt/actions/runs/52073899671) · [Android and Native Image](https://github.com/Heapy/reflekt/actions/runs/52073924424)

After publishing the local fixtures, run `python3 integration/ktor.py --kotlin 2.5.0 --mutate` and `python3 integration/ktor/serialization.py --kotlin 2.5.0`. Repeat with `2.4.21`. Compare the responses in `build/ktor-<version>/summary.json`. The two compilers, four engines and two loading modes cover 208 HTTP responses. The harness must reject all eight replacements of generated adapters with ordinary bytecode.

Run `integration/check.sh` for JVM behavior and [Android bytecode checks](../integration/closed_bytecode.py). Changes to the closed application or its toolchain run the [application assertions](../integration/app/src/main/kotlin/Rpc.kt) on Android API 26 for both Kotlin versions in pull requests and on pushes to `master`. Dispatch `Closed JVM application` to cover API 26, API 36 and Native Image. Each artifact includes the toolchain, input digests and output sizes. A missing indexed handler must fail before the application prints its success marker.

- [x] Exercise Ktor routing, a DI container, a JSON serializer, an event bus and RPC handlers. Assert externally visible behavior including errors, defaults and suspension.
- [x] Include mixed Java/Kotlin projects, plugin-based applications with isolated loaders and precompiled third-party libraries. Distinguish code compiled with Reflekt from calls inside unchanged dependencies.
- [x] Extend the [closed application checks](../.github/workflows/closed.yml) with representative application paths after Android shrinking and GraalVM native compilation.

### 12. Compatibility matrix

The [consumer matrix](https://github.com/Heapy/reflekt/actions/runs/52082474479) completed all 15 jobs. The [pairwise plan](../integration/compatibility/matrix.py) covers 91 feasible pairs in 11 stable rows. Its report lists excluded and unscheduled combinations. Removing a necessary row fails validation. The [Android lanes](../.github/workflows/closed.yml) exercise both API levels on a manual run. Cancelled jobs on later revisions still require a rerun.

- [x] Keep both supported DevKit targets on every PR. Add a non-blocking Kotlin EAP lane for early warnings.
- [x] Cover supported combinations of JDK 17, 21 and 25, HotSpot, OpenJ9 and GraalVM, Linux, macOS and Windows, x86-64 and ARM64.
- [x] Exercise minimum and current supported Gradle and Android versions. Include clean, incremental and cached builds.
- [x] Use pairwise coverage for routine runs. Pin and record exact versions. Identify untested combinations explicitly.

## P1 · Performance and architecture

### 13. Performance regressions

The [standard JVM matrix](https://github.com/Heapy/reflekt/actions/runs/52268791963) at `df20b3f2` reproduced all 248 rows from raw JMH data. These are one-thread means in ns/op with 95% intervals across three fork means. Each fork ran four warm-up iterations and six one-second measurement iterations. Reflekt Lite uses the indexed adapter.

| Operation | Full | Lite | Reflekt | Reflekt Lite |
|---|---:|---:|---:|---:|
| Call with no arguments | 8.93 ± 0.02 | 9.58 ± 1.49 | 4.33 ± 0.05 | 3.73 ± 0.01 |
| Generic signature | 4.19 ± <0.01 | 458.26 ± 31.41 | 8.39 ± 0.14 | 7.10 ± 0.04 |
| Suspend call | 114.45 ± 2.59 | 534.30 ± 20.38 | 68.31 ± 2.35 | 71.13 ± 7.39 |
| Find and invoke, 32 receivers | 106.01 ± 0.91 | 139.17 ± 2.20 | 69.65 ± 11.32 | 73.75 ± 2.08 |

The generic probe favors Full. The separate annotation search took 15.73 ± 0.72 ns/op with Full and 6.75 ± 0.04 with Reflekt. No Lite comparison was collected for that operation.

[Paired comparisons](https://github.com/Heapy/reflekt/actions/runs/52268780864) at the same commit compare each workload on its own host with `b3aed5fc`, except the handle control at `ab723b11`. Replaying nine completed groups reproduced 213 decisions. Adapters, generic calls and misses met all of their targets. The other six groups had misses or inconclusive results. With 256 receivers and 16 threads, Reflekt Lite pair invocation rose from 77.304 to 106.204 ns/op. Caller allocation stayed at 64 B/op while the JMH GC counter rose from 64.00008108 to 64.00011105 B/op. Both measurements remain in the report. In the focused dispatch workload a default call rose from 20.598 to 24.577 ns/op with Reflekt and 16.573 to 23.712 with Reflekt Lite. The primary job failed during aggregation and supplies no overall verdict.

[A complete primary run](https://github.com/Heapy/reflekt/actions/runs/52354302121) at `aed69163` reproduced 108 decisions from the archived observations. Against `b3aed5fc`, 71 met the budget, eight missed and 29 were inconclusive. The API default-argument call grew from 24 to 40 B/op for Reflekt and Reflekt with Full. Both allocation observers agree. The Lite adapter's metadata read rose from 0.506 to 0.573 ns and its dispatch default call from 16.359 to 24.234 ns. Their JMH allocation counters increased by less than 0.0001 B/op each. Both still count as misses.

The [12 paired build runs](https://github.com/Heapy/reflekt/actions/runs/52369152430) at `f6bf9653` met all three build targets. For 500 classes the compressed index shrank from 2,277.36 to 1,067.33 KiB. Clean Kotlin overhead above Full fell from 1,928.75 to 1,096.75 ms. The minimal runtime was 199.15 KiB. Both comparisons used format 40. The local format 41 runtime at `437f7ec6` measures 216,138 bytes, 11,338 bytes above the original target.

The [catalog experiment](https://github.com/Heapy/reflekt/actions/runs/52369137708) paired `b3aed5fc` with `f6bf9653`. Replaying 1,800 raw JVM observations and GC logs reproduced the summary. Four workloads cover 32 classes with 1 or 64 methods, 256 with 8 and 1,024 with 1. Each edit recompiled one source. The [probe](../integration/profile/HeapProbe.java) loads the class before measuring its first construction, lookup and invocation. The filesystem cache was uncontrolled.

With 1,024 classes and one lookup, Reflekt opened one provider. Median first access was 104.56 ms, compared with 277.69 ms for Lite and 354.98 ms for Full. The paired 95% interval for Reflekt's change was −11.10 to +7.13 ms. The immediate second lookup slowed from 22.45 to 47.34 µs (+22.78 to +37.23 µs). This second pass in a fresh process also regressed in the [earlier run](https://github.com/Heapy/reflekt/actions/runs/52255679513). Warm JMH calls measure a different phase.

| Process growth in KiB | Original Reflekt | Reflekt | Lite | Full |
|---|---:|---:|---:|---:|
| Live heap after 1 class | 128 | 151 | 491 | 1,952 |
| Live heap after 1,024 classes | 14,801 | 8,824 | 10,811 | 26,742 |
| Metaspace after 1,024 classes | 26,990 | 17,189 | 5,242 | 8,771 |
| Compressed class space within Metaspace | 6,683 | 3,481 | 426 | 821 |

Touching every class opened 1,024 providers. Reflekt used less live heap than Lite or Full and more Metaspace than either. Heap deltas compare full-GC histograms from a separate process. The shallow size of Reflekt objects rose from 1,072 to 1,322 KiB, excluding shared collections and arrays. Metaspace includes compressed class space.

In the [two-daemon run](https://github.com/Heapy/reflekt/actions/runs/52255702780) each version ran six paired clean builds of 1,000 classes and six one-file edits. The median peak RSS of the Kotlin daemon fell in both phases.

| Kotlin | Clean, MiB | Incremental, MiB | 95% interval for clean change, MiB |
|---|---:|---:|---:|
| 2.4.21 | 1,113 → 888 | 1,205 → 980 | −240 to −194 |
| 2.5.0 | 1,152 → 1,024 | 1,189 → 1,068 | −140 to −120 |

Gradle peak RSS and the [in-process compiler](https://github.com/Heapy/reflekt/actions/runs/52255690114) had intervals crossing zero. See the [measurement workflow](../.github/workflows/performance-audit.yml) for the `metadata`, `memory-daemon` and `memory` inputs. Use the standard profile and a clean checkout.

The [large-project run](https://github.com/Heapy/reflekt/actions/runs/52268804131) at `df20b3f2` used five build pairs after warm-up and 11 fresh JVMs per case. The narrow configuration indexes one class. The table shows medians. Application JAR size excludes dependencies.

| Classes | Index | Clean Kotlin, ms | One-file edit, ms | App JAR, KiB | First use, ms |
|---:|---|---:|---:|---:|---:|
| 1,000 | Full | 1,383 | 240 | 702.0 | 206.7 |
| 1,000 | All | 3,719 | 278 | 3,005.9 | 65.0 |
| 1,000 | One | 1,627 | 277 | 705.9 | 62.1 |
| 10,000 | Full | 9,678 | 402 | 7,033.2 | 216.9 |
| 10,000 | All | 27,347 | 518 | 30,101.1 | 94.8 |
| 10,000 | One | 10,162 | 457 | 7,037.1 | 65.9 |

The [Android DEX comparison](../.github/workflows/dex-pair.yml) builds the same [dispatch sample](../integration/dex-pair/src/main/kotlin/App.kt) from the current checkout against `b3aed5fc` and the candidate. Both use REPORT, the same stdlib, R8 release settings, mapping output and minimum API 26. The original monolith exported Full, so the sample excludes it from both classpaths. Neither Full nor Lite is passed to R8. On API 26 the candidate must pass and the original must reproduce its [missing `Class.getPackageName` error](https://github.com/Heapy/reflekt/actions/runs/52261390768). Both unmodified DEX files must pass all four inputs on the same API 36 emulator. The [paired run](https://github.com/Heapy/reflekt/actions/runs/52263961119) confirmed a size regression at `c592af10`. Uncompressed DEX grew from 46,456 to 72,664 bytes on Kotlin 2.4.21 (+56.4%) and from 46,572 to 73,116 on 2.5.0 (+57.0%). Both grew from 102 to 129 class definitions. This measurement has no size threshold.

[Eight pairs of C2 profiles](https://github.com/Heapy/reflekt/actions/runs/52378424323) at `87a472ec` reproduced the receiver counts, call sites, GC events and allocation counters from the raw archive. For 32 receivers HotSpot declined to inline the Reflekt route at bytecode offset 31. The compiled callee retained a virtual invocation at offset 19. The caller has no inline receiver sample there. These data describe the compiler decision, without attributing timing differences to it.

The [manual HotSpot 17 workflow](../.github/workflows/jit-evidence.yml) runs the original `b3aed5fc` and the selected commit sequentially on one runner. It backports the same receiver sources to the original fixture. For both Reflekt adapters, one worker rotates across 1, 32, 256 and 1,024 classes. The archive includes the actual runtime classpaths, order probes, allocation counters, class loads, G1 logs and compilation XML. Replay verifies the last live C2 compilation of both the matrix caller and standalone `PairRoute.invoke`. It reports their dispatch sites separately. When C2 records `already compiled into a big method` followed by a direct call to that compiled method at the same bytecode position, the report shows the refusal and marks the caller body unavailable. An unconfirmed refusal, invalidated compilation or missing standalone profile fails the audit.

Launch with `gh workflow run jit-evidence.yml --ref master`. For replay, set `run` and `attempt` to the run ID and attempt number in a clone containing the tested commit. Replay reads the JARs without executing the archived classes.

```sh
sha=$(gh run view "$run" --json headSha --jq .headSha)
work=$(mktemp -d)
gh run download "$run" --name "jit-evidence-$attempt" --dir "$work/evidence"
git archive "$sha" integration | tar -xf - -C "$work"
python3 "$work/integration/jit_pair.py" "$work/evidence" --replay --after "$sha"
```

`diagnostics.json` records the JVM arguments, compilation generations, inline failures and receiver samples. Worker B/op and whole-process G1 pauses are observations. Setup, controls and warmup contribute to the GC counts. Timing and allocation budgets still use the paired benchmark workflows.

- [ ] Extend the [performance budgets](architecture.md#performance-gates) with JIT inlining, allocation profiles, megamorphic sites, GC, retained metadata, Gradle daemon memory, compiler peak RSS and post-R8 DEX size.
- [x] Measure first access per class separately from JVM startup. Label filesystem cache state and reserve cold-cache comparisons for controlled hosts.
- [x] Test scaling with catalog size, members per class and classes touched. Track lookup cost, providers opened, retained metadata, clean generation time and files invalidated by a one-file edit.
- [ ] Compare baseline and candidate on the same host and JVM. Report uncertainty and rerun inconclusive regressions before blocking a change.

### 14. Architecture checks

[Enforcement and limitations](architecture.md#enforcing-boundaries) · [CI](https://github.com/Heapy/reflekt/actions/runs/52063204715) · [Negative bytecode fixtures](../gradle/architecture/ArchitectureFixtures.java)

The build checks both DevKit outputs and the published runtime graph. Local alias tracking detects IR collection writes inside a method. For semantic equivalence, run `integration/check.sh` separately on both Kotlin versions. Removing an optimization from the controls, bypassing the binder or changing a provider signature without a decision must fail.

- [x] Extend [module boundaries](../gradle/architecture.gradle.kts) with package cycle detection and negative fixtures that prove forbidden dependencies fail.
- [x] Verify recognition cannot emit IR, analysis does not mutate source IR, diagnostics consume resolution decisions and optimizations preserve eligibility.
- [x] Keep argument binding in core. Check that Full and Lite use the same invocation semantics.
- [x] Require each optional pass to have a disabled control. Require an explicit index format compatibility decision for every generated ABI change.

### 15. Operation coverage

[Reproduce and replay](contributing.md#checking-coverage-by-operation) · [CI matrices and optimization controls](https://github.com/Heapy/reflekt/actions/runs/52088172847)

Local replay at `7df58fe8` checked the executed IDs and exact bytecode selectors in all nine columns. The earlier [Linux comparison](https://github.com/Heapy/reflekt/actions/runs/52088172847) at `e26d8542` matched macOS byte for byte for the then-current 246 and 248 signatures. Replacing `isOpen` with `isSealed` must fail even when both return false.

| Compiler | Signatures | Platform only | Passed cells | Inapplicable cells | Missing or failed |
|---|---:|---:|---:|---:|---:|
| 2.4.21 | 247 | 20 | 2,144 | 79 | 0 |
| 2.5.0 | 249 | 21 | 2,159 | 82 | 0 |

As a sensitivity check, substituting `Kind.VALUE` for `Kind.CONTEXT` in `indexedContextParameters` changed `[label]` to `[]`. The saved fixture reproduced that mismatch and passed on the unmodified runtime.

- [x] Generate a coverage matrix keyed by the registry's complete signature, API surface and Kotlin version. Associate each cell with an executable test ID and its latest result.
- [x] Track positive, negative, differential, bytecode, incremental and adapter cases. Distinguish passed, failed, missing and justified inapplicable cases.
- [x] Fail a PR when a newly supported operation lacks required cases, a linked test disappears or an unsupported operation loses its diagnostic checks.
- [x] Use `KCallable.contextParameters` as the first end-to-end example. Verify that recognition, lowering, diagnostics and the generated capability table agree.

## P2 · Release verification

### 16. Published artifacts

The [published consumer tests](contributing.md#checking-publication-contents) caught a [stale format pin](https://github.com/Heapy/reflekt/actions/runs/52241888345). The migration now finds the previous format in first-parent history. At `352d53b6`, local macOS runs on both K2 versions reproduced all 79 publication files by SHA-256 across independent checkouts. Each checkout verified 11,157 local links across 418 pages. Each compiler ran 18 JVM samples, compiled seven portable targets and verified a failed mixed installation followed by a successful format 39 → 40 rebuild.

Swapping iOS and Linux metadata or selecting a sources JAR for compilation failed the variant checks. Both JVM jobs and the 2.5.0 portable job passed in [hosted verification](https://github.com/Heapy/reflekt/actions/runs/52254668644). The 2.4.21 portable job still needs a macOS runner. These rehearsals publish only to a local repository.

- [x] Build twice from independent checkout paths with fixed toolchains. Compare artifact hashes and report differing ZIP entries.
- [x] Inspect JAR contents, POMs, Gradle Module Metadata, plugin markers, sources and Dokka output. Resolve each supported dependency combination in a clean external consumer.
- [x] Compile documentation examples and validate site links. Exercise index format upgrades and mismatched versions, including the documented rebuild procedure.

## CI targets

These are duration targets. Compare each job separately from queue time. Keep long campaigns off the pull request path and promote minimized regressions into the fast suite.

| Lane | Trigger | Target duration |
|---|---|---:|
| Fast verification | PR | ≤ 5 min |
| Full and Lite differential | PR | ≤ 15 min |
| Architecture and operation coverage | PR | ≤ 5 min |
| Incremental matrix | PR | ≤ 15 min |
| Mutation testing | Nightly | ≤ 60 min |
| Differential fuzzing and random edits | Nightly | 1–3 h |
| Memory and concurrency | Nightly | ≤ 60 min |
| Platform compatibility | Nightly | ≤ 90 min |
| Performance budgets | On demand and before release | 1–3 h |
| Release verification | Before release | ≤ 30 min |
