# Reflekt Quality & Reliability

[Milestone](https://github.com/Heapy/reflekt/milestone/2) following [Architecture 2.0](architecture.md). For every supported program, preserve observable Kotlin behavior across optimization settings, compilation histories and valid class-loading orders.

The [delivery plan](roadmap.md#quality-and-reliability) owns the checklists and acceptance decisions. This record links each area to its evidence and limitations. The [K2 matrix](../.github/workflows/gradle-build.yml) exercises integrated changes. The [nightly workflow](../.github/workflows/quality.yml) expands the inputs, tests publication races and applies mutations. The [release rehearsal](../.github/workflows/release-verification.yml) uses local repositories only.

## Local verification

Use JDK 17. Run `./gradlew publishAllPublicationsToFixtureRepository` once after compiler or runtime changes. These commands exercise one compiler. Repeat with `2.4.21` for changes to shared semantics or compiler integration.

| Area | Command |
|---|---|
| Full and Lite | `python3 integration/fuzz.py --kotlin 2.5.0 --seed 731 --count 6` |
| JVM type relations | `./gradlew -p integration/compiler_mutation typeRelationInputs && python3 integration/type_relations.py --kotlin 2.5.0` |
| Binary classpath roots | `./gradlew -p integration/compiler_mutation typeRelationInputs && python3 integration/output_roots.py --kotlin 2.5.0` |
| Metamorphic invariants | `python3 integration/metamorphic.py --kotlin 2.5.0` |
| Incremental history | `python3 integration/stateful.py --kotlin 2.5.0 --seed 2501 --edits 22` |
| Targeted source histories | `integration/check.sh 2.5.0 histories` with `REFLEKT_ANNOTATION_JAVA` pointing to JDK 25's `java` |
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

[Checklist](roadmap.md#differential-fuzzing)

The pull request suite compares the same six programs on both targets in eight pass configurations. Each nightly target partitions 2,048 ordinals across four jobs. The [reference transcript](../integration/fuzz/reference.json) pins the input digest and both observed outputs for known [library defects](library-bugs.md).

To audit a completed run, use its checkout and download all ten seed archives without merging them. The [offline verifier](../integration/generated_matrix.py) checks the commit in each fuzz plan, execution log and reducer manifest against the requested SHA. It reconstructs observation counts from the Kotlin sources, replays build reports and ZIP inventories, and checks the deliberately retained provider against the previous bytecode.

```sh
gh run download "$RUN" --pattern "seed-$SEED-*" --dir build/generated-reports
python3 integration/generated_matrix.py --input build/generated-reports --seed "$SEED" --revision "$(git rev-parse HEAD)"
```

At `c01ffd46` offline replay of [seed 2026364](https://github.com/Heapy/reflekt/actions/runs/52774667682) matched 156,176 observations from 2,048 programs per Kotlin version. Both 100-edit histories reproduced nine expected failures and detected the stale provider. At `478bd058` [seed 2026367](https://github.com/Heapy/reflekt/actions/runs/52706528033/attempts/1) matched 155,592 observations per version. An injected binding error reduced a 33-argument call to the offending parameter, `p31`. See [replay](contributing.md#replaying-a-failure) for exit codes.

| Generated cases | Defects to expose |
|---|---|
| Inheritance depth 1–10, interfaces, overrides and overloads | Missing members, wrong declaration or JVM signature |
| Generic bounds, variance, projections, nullable types and stars | Incorrect substitution or subtype relations |
| Nested, inner and value classes | Wrong outer receiver, boxing or mangling |
| Defaults, varargs and explicit nulls | Confusing omission with null, wrong default masks at 31/32/33 and 63/64/65 parameters |
| Suspend calls, bound references and throwing expressions | Double evaluation, misplaced continuation or lost exception |
| Visibility, delegated properties and annotations | Access leakage, wrong delegate, retention or use-site target |

The [type matrix](../integration/type_relations.py) compares all 866,761 ordered pairs of 931 JVM types. It runs Full, direct core and both lowered directions without a fallback provider. The test checks the exact signatures, source locations and bytecode. A foreign class with no index exercises the unknown result separately. Reversing the arguments to `indexedIsSupertypeOf` breaks the lowered program on `String` and `String?` while the other two programs still agree.

The [inherited suspend probe](../integration/compiler_oracles/Masks.kt) caught two dispatch errors at `27227bef` on both compilers. One context plus 31 value parameters requested an extra mask, causing `NoSuchMethodError`. With 32 value parameters the same context needlessly required a [dependency index](../integration/compiler_oracles/MaskLibrary.kt). Count contexts and values, excluding both receivers. After the fix, 30 cases around 32 and 64 bits matched direct calls in source, indexed dependencies and incremental rereads with passes enabled and disabled on both K2 versions (360 comparisons).

The [pass matrix](../integration/scenarios/InvocationErrors.kt) now checks both `callBy` and `callSuspendBy` on declared and inherited functions. The ordinary and context cases returned 7 and 38 respectively, with all optimizations, none and each pass disabled separately on both compilers. Full threw `KotlinReflectionInternalError` on all eight calls per compiler.

Set `REFLEKT_CONVERSION_JAVA` to a JDK 25 `bin/java` for [pass isolation](../integration/optimizations.sh) on JDK 17. On each JVM the installed probe must match the complete Full scenario output with and without `kotlin-reflect` on its classpath. Full exposes one extra `Enum.finalize` row on JDK 17. The [Lite suite](../integration/lite.sh) compares 363 outputs across four configurations on each JDK.

The [conversion suite](../integration/scenarios/static/ConversionFailures.kt) covers 37 failures and checks that a throwing constructor runs exactly once. Before `25fdcc38`, generated calls lost causes for null primitives and invalid JVM constructor arguments on JDK 25. Before `1824c1f7`, [wrong value-class wrappers](../integration/scenarios/ValueArguments.kt) could initialize a file or constructor owner on either JVM. The 19 additional cases check initialization order, private access, receiver precedence and nullable wrappers.

[Inherited value classes](../integration/scenarios/InheritedValues.kt) cover 72 positional, named and typed calls, three calls omitting four defaults and four nullable property writes. Check [F27–F30](library-bugs.md) separately in every process. A matching return value can hide corruption of the generic field. The [frozen consumer](../integration/dependency-update.sh) also checks a newly installed method accepting an initially unused type parameter, then downgrades the parent.

[Mixed callers](../integration/scenarios/ForeignKeys.kt) exchange argument maps with [untransformed Java](../integration/scenarios/java/cases/NativeKeys.java). The previous runtime rejected the constructor keys on both Kotlin versions with Full installed. Also check the [frozen clients](../integration/binary-members.sh) with Full alone. An adapter can change which implementation supplies an incomplete member group.

[Class queries](../integration/scenarios/ClassAnnotations.kt) check initialization of enum defaults on the owner, superclass and interfaces. On Kotlin 2.4.21 the name of an unbound getter keeps its class cold. On 2.5.0 it loads the class. Both versions load only the class and its superclass for a bound setter until the first invocation or descriptor read. [Fresh class loaders](../core/src/test/kotlin/io/heapy/reflekt/IndexedClassAnnotationTest.kt) isolate each query from previous JVM annotation reads.

[Method bound tests](../core/src/test/kotlin/io/heapy/reflekt/DescriptorVariablesTest.kt) isolate parameter enumeration, receiver types and regenerated argument maps from bound resolution. At `0b65e7f6` the [differential checks](../integration/compare.sh) passed on JDK 17 and 25. On 2.4.21 a method's first result, value type or type parameter read initializes its bound classes in declaration order. On 2.5.0 these reads stay cold.

[Owner variables](../integration/scenarios/ClassAnnotations.kt) stay cold while a caller navigates a nested return type. The [standalone regression](../integration/compiler_oracles/regressions/OwnerBound.kt) compared Full, the standalone index and the index with Full in two fresh JVMs each. At `e808b536` all three paths initialized the bound on the nested classifier read on 2.4.21 and stayed cold on 2.5.0.

[Member annotations](../integration/scenarios/MemberAnnotations.kt) used to initialize an unrelated enum on a plain call. Check call order against user map lookups, constructor defaults, failed initialization and retry. A bound getter, setter or setter parameter can load sibling methods and then constructors on both versions. Kotlin 2.5 reads the unbound member independently. Verify `@JvmStatic` calls with and without a receiver, including a setter with no annotations of its own. A bare last argument triggers both preceding readers on constructors and Kotlin 2.5 methods. The instance receiver triggers neither. Ordinary optional parameters resolve a static caller before the first map lookup. Value-class defaults alone defer that read until binding succeeds. JDK 17 can enumerate identical classes in different orders across processes. Check the order inside each JVM. The [core tests](../core/src/test/kotlin/io/heapy/reflekt/DeferredAnnotationsTest.kt) also exercise overloads, missing signature types and concurrent publication. The [frozen bridge](../integration/binary-members/Bridges.kt) keeps six enum initializers cold during lookup and invocation. Kotlin 2.4 loads five on method access and the property separately. Kotlin 2.5 loads one per read.

The [frozen STRICT client](../integration/annotation-replacement.sh) replaces two marker annotations with enum defaults. Neither an ordinary method call nor an explicit argument may initialize them. The first method annotation read loads both on 2.4.21 and just the method on 2.5.0. Reading the parameter’s local wrapper then loads the nested binary default on both.

At `bd319a66` a JDK 17 comparison with fresh enums on signature classes found 28/29 differing initialization traces on 2.4.21 and 18/29 on 2.5.0. [Signature tests](../integration/scenarios/ClassAnnotations.kt) check that 2.4.21 reads property types before function parameter and return types, even when the member list sorts differently. Kotlin 2.5.0 leaves these types cold during declared member enumeration and loads the property type on a bound getter’s first parameter lookup. Direct Kotlin invocation and ordinary property access stay cold. At `a10f70f1`, 78/78 order and reference checks passed on 2.4.21 and 74/78 on 2.5.0 on each of JDKs 17 and 25.

At `09076d0f` all 78 Kotlin 2.5.0 order and reference checks passed on JDKs 17 and 25, along with 78 separate overload cases covering nullability, variance, method bounds, overrides and inherited return types. The [mixed-name check](../integration/scenarios/ClassAnnotations.kt) reads four markers on 2.4.21 at declared lookup. On 2.5.0 it reads none until an unbound property selects a single overload group, then two more on inherited lookup.

At `0e17583f` all 142 fresh-enum observations per Kotlin version matched Full on JDKs 17 and 25. [Caller checks](../core/src/test/kotlin/io/heapy/reflekt/CallerHeadersTest.kt) cover failed positional calls, missing arguments, throwing maps, concrete constructor bounds and implicit setters. On 2.4.21 a constructor annotation query initializes both parameter classes. On 2.5.0 an unannotated constructor stays cold until parameter annotation lookup. A throwing required-argument map reaches `containsKey` first on 2.5.0.

At `8648b554`, 42/52 additional Kotlin 2.5.0 traces differed around defaults, value classes and missing arguments. At `997735f5` all 52 matched on both Kotlin versions and both JDKs. The [differential suite](../integration/compare.sh) checks a throwing map followed by an omitted value-class argument on the same handle.

Record [reference-library discrepancies](library-bugs.md) by exact version, fixture and expected result. Fail if an exception stops matching. Never suppress a whole operation for one discrepancy.

### 2. Metamorphic testing

[Checklist](roadmap.md#metamorphic-testing)

Each version passed 232 [invariant checks](../integration/metamorphic.py) across eight configurations. The [bytecode check](../integration/metamorphic_bytecode.py) verifies the six passes at specific executed calls. Compilation reports and Kotlin module names prevent a second copy of the enabled JAR from passing as a disabled build. Arbitrary generated programs need not trigger every optimization.

### 3. Mutation testing

[Checklist](roadmap.md#mutation-testing)

The [Linux PIT run](https://github.com/Heapy/reflekt/actions/runs/52263973267) at `c592af10` killed 1,859 of 2,061 core mutations (90.2%). The denominator includes 155 survivors, 32 uncovered sites and 15 timeouts. No equivalent mutations were excluded. Type relations reached 311/323, binding 131/133 and resolution 294/307. See `mutants-pit` for locations. Named tests caught all 15 seeded faults across core (4), compiler (5) and optional passes (6). The [artifact guide](../integration/mutation/README.md#reading-the-evidence) explains the separate outcome files and review requirements. The compiler has its own [calibration](#compiler-calibration).

The [owner initialization tests](../core/src/test/kotlin/io/heapy/reflekt/InvocationOwnerTest.kt) use a fresh class loader for each scenario. In a separate focused run, the tests detected all six previously missed faults in owner initialization. This does not change the recorded full score.

| Area | Acceptance minimum |
|---|---:|
| Core overall | 90% |
| Type system and argument binding, each | 95% |
| Resolution | 90% |
| Compiler transformations | 40% |

Run the [complete compiler campaign](../integration/compiler_mutation/README.md#acceptance) on the integrated candidate and reproduce the verdict from its evidence. Count a site once across both K2 versions, retain every selected site in the denominator and round required counts up. A timeout, harness error or unstable observation blocks the paired campaign. Track **85%** as a long-term engineering goal independent of milestone closure and feature development.

PIT enforces all four JVM thresholds on exact counts. A scope without applicable mutants fails. Uncovered and timed-out cases stay in the denominator. The [calibration run](https://github.com/Heapy/reflekt/actions/runs/52277885890) scored 1,889/2,111 (89.5%) and passed under the earlier reporting-only policy. Replaying its archive now fails the core gate. With accessor and bound parameter tests at `bd9e7a23`, local PIT on JDK 17 reached 1,912/2,115 (90.4%), including 32 uncovered sites and 15 timeouts. Compiler campaigns assess their own denominator separately.

The [December 29 run](https://github.com/Heapy/reflekt/actions/runs/52481882069) at `8265c332` missed the core threshold by three kills (2,100/2,336). With [rebound member tests](../core/src/test/kotlin/io/heapy/reflekt/ReboundMemberTest.kt) and [incomplete parent rows](../core/src/test/kotlin/io/heapy/reflekt/ProjectedMemberTest.kt), [Linux PIT](https://github.com/Heapy/reflekt/actions/runs/52492185464/job/162392842249) at `1777b518` killed 2,107/2,336 (90.2%). It reported 185 survivors, 28 uncovered sites and 16 timeouts. Types reached 319/328, binding 148/149 and resolution 281/295. Local JDK 17 PIT reproduced these counts after the binder change at `f212bda8`.

At `3700f4a7`, local JDK 17 `integration/mutation.py --suite all --offline` killed 2,174/2,406 core mutations (90.4%) with 188 survivors, 28 uncovered and 16 timed out. [Linux at `057c99ae`](https://github.com/Heapy/reflekt/actions/runs/52521983034/job/162493450168) killed one more with 15 timeouts. The three narrower PIT counts stayed unchanged. All four core and twelve compiler seeds failed their named checks. These seeds are separate from the compiler campaign.

Local JDK 17 PIT at `4a1a0f98` and [Linux at `9cf0ff11`](https://github.com/Heapy/reflekt/actions/runs/52531461470) both killed 2,216/2,459 core mutations (90.1%). Each reported 198 survivors, 29 uncovered sites and 16 timeouts. All three narrower counts stayed unchanged.

At `66a345de` Linux JDK 17 PIT killed 2,280/2,534 core mutations. The displayed 90.0% fell one short of the exact 2,281 minimum. All 16 seeds failed their named checks. After adding [custom facade](../core/src/test/kotlin/io/heapy/reflekt/CatalogRegistrationTest.kt) and [incomplete hierarchy](../core/src/test/kotlin/io/heapy/reflekt/IsolatedTypeGraphTest.kt) cases, JDK 17 on macOS at `0412d1a2` killed 2,284/2,534 (90.1%) with 205 survivors, 29 uncovered sites and 16 timeouts. Types reached 371/385, binding 151/154 and resolution 282/296. The [report](../integration/mutation.py) now includes the exact minimum.

At `257244d7` [hosted PIT](https://github.com/Heapy/reflekt/actions/runs/52636271864/job/162886689348) killed 2,291/2,540 core mutations. The 205 survivors, 29 uncovered sites and 15 timeouts remain in the denominator. Types reached 371/385, binding 151/154 and resolution 282/296.

At `e416abfb` Linux JDK 17 killed 2,364/2,626 core mutations, exactly the required minimum. PIT reported 213 survivors, 33 uncovered sites and 16 timeouts. Binding reached 172/177. Types and resolution were unchanged. All 16 seeds failed their named checks on both compilers.

The [hosted core check](https://github.com/Heapy/reflekt/actions/runs/52685289781/job/163048830209) at `a0a6471b` killed 2,594/2,883, one short of 90%. The same code at `31546ccb` reached 2,595 locally on macOS JDK 17. The raw PIT records differed at `CallableCache.kt:42` only. An invalid probe mask timed out on Linux and failed a test locally.

[Core](https://github.com/Heapy/reflekt/actions/runs/52770666958/job/163334318826) fell 30 kills short of 90% at `33fdcbb8`. At `c01ffd46`, [Linux CI](https://github.com/Heapy/reflekt/actions/runs/52774667682/job/163348026174) and macOS agreed on all 3,573 PIT outcomes. Core passed at **3,228/3,573** with 274 survivors, 54 uncovered sites and 17 timeouts. Types passed at 373/386, binding at 234/243 and resolution at 311/324. Replay from each host’s XML and console log reproduced its four reports byte for byte. The [launcher](../integration/mutation.py) allows 45 minutes for PIT within the one-hour job. Individual mutant limits are unchanged.

Linux PIT at `ea345321` missed the core minimum by one kill despite rounding to 90.0%. After [linked method tests](../core/src/test/kotlin/io/heapy/reflekt/LinkedObjectMethodTest.kt), `36589f6f` passed **all four thresholds** on Linux JDK 17. Core killed 3,292 of 3,651 (minimum 3,286), types 373/386, binding 232/243 and resolution 311/324. Core retained 286 survivors, 56 uncovered sites and 17 timeouts. The [reader](../integration/mutation.py) maps inlined initializer bodies to their callers. Independent macOS replay of the Linux XML and log reproduced all four report files byte for byte.

#### Compiler calibration

Archived campaigns retain the thresholds and verdicts from their original revisions. Replay them with the matching checkout. Historical scores and pilots cannot establish candidate acceptance.

The [121-input campaign](https://github.com/Heapy/reflekt/actions/runs/52622413753) at `33c60d07` paired 3,773 of 4,000 sites. The gate credited 1,001 application changes and 640 REPORT changes, or 1,641/4,000 (41.0%) against 3,400 required. Workers ran 10,039 trials and skipped 3,800 after confirmation. One harness error blocked acceptance independently of the score.

Linux replay of the [controls](https://github.com/Heapy/reflekt/actions/runs/52622413753/artifacts/18191718921) reproduced plan `67bfd27ed5178f5829a75fee1d4eb19cee6ae4b35e55c086422dcb9a55b8f129`. Replaying all 48 [shards](https://github.com/Heapy/reflekt/actions/runs/52622413753/artifacts/18208454444) with `--gate` reproduced the failure and all seven merged files byte for byte.

The [93-input campaign](https://github.com/Heapy/reflekt/actions/runs/52541487089) at `646b0741` credited 872 application changes and 429 REPORT changes, or 1,301/3,793 (34.3%) against 3,225 required. Workers ran 10,259 trials and skipped 2,698 after confirmation. Sixteen timeouts and two harness errors earned no credit. See the [remaining coverage limit](compiler-mutation-progress.md#verified-baselines).

On Linux x64 with Temurin 17.0.21.1+2, the matching checkout restored the frozen compiler plan and replayed all 48 shards from the verified GitHub archive. The gate failed again. Both files matched CI byte for byte.

| Revision | Replay output | SHA-256 |
|---|---|---|
| `646b0741` | `profile-results.json` | `dedce129fbd4a3f0b96864d1a0632bc1514d79b6df37c47e3d2f2248809ad965` |
| `646b0741` | `summary.json` | `c93a6a5b224dd01ac1a951e05f5e4db55bc5a3b4ed18430b1ae2b671f197bd6c` |
| `33c60d07` | `profile-results.json` | `8f5d58b63035be074043e994406fa69e2fa381d77af0f961bb2518fb60f6a2fc` |
| `33c60d07` | `summary.json` | `4c4d0876ff56e53afc462c98114f77587f620c5539c598c180a98abad6f8dd5e` |

The [88-input campaign](https://github.com/Heapy/reflekt/actions/runs/52492180597) at `1777b518` failed the gate. Across 48 shards the grader credited 782 application results and 389 public REPORT changes, or 1,171/3,579 (32.7%) against a minimum of 3,043. Each site could use up to three paired inputs. The workers ran 7,802 trials and skipped 1,658 after a confirmed change. Twelve trials timed out.

Of the 2,408 uncredited sites, 97 had no coverage, 95 had coverage on only one K2 version and 317 exhausted their paired inputs. Four were blocked and 1,895 still had untried inputs. All twelve timeouts were in [initialization name selection](../compiler/src/commonMain/kotlin/io/heapy/reflekt/plugin/generation/FileInitialization.kt). The [archive verifier](../integration/recheck_compiler_profiles.py) reproduced the score and found no changes in the 3,542 trials eligible for report review.

Each occupied JVM name rules out at most one candidate for the initialization method. The [bounded search](../compiler/src/commonTest/kotlin/io/heapy/reflekt/plugin/FileInitializationTest.kt) tries at most one more candidate than the number of names, including conflicts with multifile parts and synthetic accessors. Replaying all four rejection mutations against `array-roles`, `bindings` and `suite` on both compilers now yields 24 explicit compiler errors and no timeout. Compiler errors earn no credit.

An independent check selected all 75 sites with exactly four paired inputs and three scheduled inputs before reading the results. On macOS ARM64 all 25 required controls matched the Linux observations and reachability on both compilers. The fourth input supplied no new credit. Forty sites already had a witness, 29 exhausted all four inputs and six had earlier report errors. This cross-host diagnostic would lower the ceiling from 3,070 to 3,041. Reopening 29 ambiguous cases from the original 317 restores the ceiling to 3,070. The historical score stays fixed and the evidence cannot rule out 3,043.

The [46-input campaign](https://github.com/Heapy/reflekt/actions/runs/52195831063) at [`688acc77`](https://github.com/Heapy/reflekt/tree/688acc77743edaf3d9741c999e1b4be009a5a620) failed the 85% gate. Of 2,633 mutation sites, 384 changed an application result and 171 changed a public report on both K2 versions. The score was 555/2,633. Crashes, timeouts, unstable runs and changes in a private trace earned no credit.

A [Linux replay](https://github.com/Heapy/reflekt/actions/runs/52221388199) checked the last unused input for 109 sites. It found 9 new witnesses, 94 sites with no witness and 6 unresolved cases. The original score stays fixed. Even with perfect detection on all other sites, 89 had no common input, 261 already exhausted their inputs and 94 exhausted them in the replay. That leaves at most 2,189. Returning all 18 ambiguous earlier cases raises the upper bound to 2,207, below the required 2,239.

This bound applies only to that compiler and those inputs. New fixtures or a different compiler require fresh controls and a complete rescore. Reproduce the [original plan](https://github.com/Heapy/reflekt/blob/688acc77743edaf3d9741c999e1b4be009a5a620/.github/workflows/compiler-profiles.yml) and [remaining input selection](https://github.com/Heapy/reflekt/blob/7bd4ff8797d39d57e5440fc95fbb143a931c9b0d/.github/workflows/last-paired.yml) from the respective revisions. The archived results are `paired-input-evidence` and `last-paired-evidence`.

A [71-input campaign](https://github.com/Heapy/reflekt/actions/runs/52226548993) at [`1b078c70`](https://github.com/Heapy/reflekt/tree/1b078c7092f43390899c56fd7c44eee9119b03de) scored 850/3,036 (28.0%). The original grader across all 48 shards reported 539 application changes and 311 public report changes on both compilers. Of the rest, 217 sites had no common input, 279 exhausted all inputs, 1,690 had unused inputs. Four of those 1,690 also hit harness errors or a timeout. Counting every unresolved site once gives at most 2,540 of the required 2,581. New fixtures need a full rescore. A [receiver-type fixture](../integration/compiler_oracles/ReceiverTypes.kt) detected 20 of 44 selected historical mutations by changing an application result on both K2 versions. It left 16 survivors, five compilation failures and three sites without paired coverage. Targeted results do not change the campaign score.

An independent replay of all 2,819 reached sites found one false positive among the 539 application credits. At `574ff692e2ea86ff60d0cbbf` (shard 10), the only witness was a different exception wrapped by `method.targetFailure`. Both compilers reproduced the changed cause in marked, uninstrumented and isolated execution. The original score above is historical. The [grader](../integration/compiler_mutation/evidence.py) now distinguishes that cause from a normal return and from receiver side effects. Any remaining profiles at that site require a fresh campaign.

The [pilot with at most three inputs per site](https://github.com/Heapy/reflekt/actions/runs/52382108707) at `af638908` needed 3,018 credits across 3,550 sites. Controls reached 3,290 on both compilers. Of 524 sampled sites, 165 changed application values, 56 changed public reports, 302 exhausted every available input without a witness and one timed out twice. Even crediting the timeout and all 2,766 untried sites would yield at most 2,988. This is a ceiling for that input set, not a projected score. A new campaign must include the additional inherited, internal, relayed and local member cases in its controls. Keep the 85% threshold and the full denominator.

The [four-compilation pilot](https://github.com/Heapy/reflekt/actions/runs/52464129706) at `8265c332` reached 3,382 of 3,569 sites on both compilers. Of 641 sampled sites, 321 earned credit, 319 exhausted their inputs and one timed out twice. The upper bound of 3,063 still allows the required 3,034. The two timeouts came from the same arithmetic mutation in [batchEnd](../compiler/src/commonMain/kotlin/io/heapy/reflekt/plugin/generation/MetadataBatches.kt). Subtracting one instead of advancing past an oversized first row caused unbounded helper generation in both `payload` and `wide-signature`. With [range checks](../compiler/src/commonTest/kotlin/io/heapy/reflekt/plugin/MetadataBatchesTest.kt) both K2 versions rejected the stalled cursor before emitting another helper. The targeted replay also rejected a negative end index. All eight outcomes were compiler errors and earned no credit.

Nine [visibility mutations](../compiler/src/commonMain/kotlin/io/heapy/reflekt/plugin/generation/ConstantGenerator.kt) crashed the pilot's minimal application. Replaying those IDs at `f1c39c3c` with [Full installed](../integration/compiler_oracles/Compatibility.kt) preserved all four visibility values but added four public fallback warnings per mutation on both compilers. Marked and uninstrumented trials agreed. This new input requires fresh controls and a full rescore.

The [binary construction probe](../integration/compiler_oracles/Creation.kt) can lose a valid factory and change an unrelated warning in the same trial. That trial earns no credit. The [rejection probe](../integration/compiler_oracles/RejectedConstructors.kt) isolates missing arguments and ambiguous constructors. Of ten previously uncredited mutations in `rejectDependencyCreation` replayed at `95c67fc6`, four added a public fallback warning and two returned a value from an ambiguous class. Both K2 versions reproduced each change without instrumentation. Four survived.

Constructor access must fail before class initialization or default evaluation on a private owner. A [public nested class](../integration/compiler_oracles/JavaFactories.kt) inside a private owner runs its own default without initializing the outer class. At `f71a1082` four mutations crashed the JVM factory probe before it reached the private owner. Moving the denied case to the rejection probe exposed initialization, default evaluation and construction for three mutations on both compilers. The fourth site was unreached in that probe. These targeted trials do not change the campaign score.

## P0 · Build correctness

### 4. Stateful incremental testing

[Checklist](roadmap.md#stateful-incremental-testing)

[Header lookup](../integration/query-history.sh) adds an enum default to a marker on the superclass of a nested class, edits the caller alone and removes the default. Before `9e6bb61a`, both K2 versions missed initialization on companion lookup even on a clean build. Before `26f7c7ad` the same call on an excluded owner initialized a sibling declared after its companion. Both versions now match clean builds. Removing the generated reader recompiles only the owner and caller. The same edit moves `End` before `Base()` without changing the JVM superclass or interface list. `Base::class.isSuperclassOf(Order::class)` must then initialize the enum on `End` before returning true.

The same history changes markers on a bound property's type argument, an excluded method's parameter and indexed constructor and method parameters. At `92e74e8d` both versions matched clean builds after each change and a caller-only edit. Getter names stay cold. Bound parameters and reflective calls initialize the corresponding enum defaults. Only 2.4.21 reads the excluded method's parameter class on declared member lookup. At `c7216f2f` both versions also matched after adding and removing defaults on indexed and excluded overload parameters.

The [archive job](https://github.com/Heapy/reflekt/actions/runs/52710951505/job/163136127955) at `268b6c4c` failed when `api.Slot` became package-private. A generated child header still referenced the class after the member row became unavailable. At `d0d529b0` both K2 versions passed the [visibility sequence](../integration/visibility-history.sh) for return, argument, nested generic and bound types. Public, package-private and restored states matched clean results, bytecode and provider hashes.

The [2.5.0 archive job](https://github.com/Heapy/reflekt/actions/runs/52722078069/job/163174195428) found that adding a method on a Java ancestor recompiled an excluded Kotlin leaf. At `ec5f3b34` only the literal query and indexed leaf depend on the JVM overloads. Both versions passed the [source and binary edits](../integration/constructor-history.sh) and the [annotation history](../integration/query-history.sh), including a query-only edit. Both [hosted archive jobs](https://github.com/Heapy/reflekt/actions/runs/52726987255) passed at `e1ea0bf8`.

The [catalog history](../integration/portable-history.sh) removes `generatedEntry` or swaps its arguments. The [adapter history](../integration/adapter-history.sh) covers ten edits to query helpers, argument conversions, scalar invokers, the index sink and the metadata builder. On both K2 versions, incremental and clean builds rejected every edit. Changing `TripleInvoker`, `rejectPrimitive` or `constructionFailure` recompiled only the edited dependency and its one emitter. Restoring the dependency recovered the original bytecode and behavior.

Before `1eb3a132`, adding or removing `liteClass` invalidated unrelated files across the module. The [Lite history](../integration/lite-history.sh) changes only the dependency. Both compilers now recompile the two Lite callers, including the one using the unchanged `litePrimary`. Execution, REPORT diagnostics and bytecode match clean builds in both directions.

At `33c60d07`, changing `PairInvoker.invokePair` could produce an `AbstractMethodError` on first use. Both compilers now diagnose ten missing or incompatible interfaces. The [binary root check](../integration/output_roots.py) swaps only the library under a frozen client. Before `d1bde20f`, clients compiled against a JAR or a class directory beneath their output kept the old scalar, array and nested annotation defaults. Both layouts now match Full and the sibling-directory control, including explicit values. The [integrated checks](https://github.com/Heapy/reflekt/actions/runs/52628612689) passed on both compilers. An independent Linux replay of seed `2026364` also matched clean builds after 35 edits per compiler.

Of 23 incompatible provider contracts on Kotlin 2.5.0, nine crashed K2 and 14 compiled silently. At `187eae02` both versions diagnosed all 23. The [permanent controls](../integration/consumer-evidence.sh) include a missing parameter slot on `MetadataBuilder` and a wrong constructor callback on `IndexSink` with an unchanged JVM descriptor.

At `9586b069`, direct invocation replaced an application-written lookup and required unrelated member helpers for `ref().call()`. Both calls now run without the standard adapter. Of nine malformed query helpers on K2 2.5.0, four crashed the compiler and five compiled silently. At `2d64ed11` both compilers diagnosed all nine and preserved all 910 valid operation samples across the two versions.

The [runner](../integration/stateful.py) checks 22 edits per pull request and 100 per nightly history. Keep the failure evidence under `build/stateful-*/`. A successful recovery must match a fresh build including the provider inventory and bytecode. The [invalidation oracle](../integration/stateful/oracle.py) checks the source set independently.

The [100-edit histories](https://github.com/Heapy/reflekt/actions/runs/52492185464/attempts/1) for seed 2026363 each had 93 successful builds including the baseline and eight expected failures. Offline replay of both archives reproduced all 202 invalidation and class inventories. The stale-provider control failed and reduced to an addition followed by deletion.

On both K2 versions, rereading [overloads from a JAR](../integration/compiler_oracles/ArchivedContract.kt) at `1777b518` lost annotation array dimensions on a `Unit?` return and an `Array<Unit?>` parameter. The JVM uses `Lkotlin/Unit;` for both boxed positions. Only a non-null function return maps to `V`. After matching the class ID, [the reader](../integration/compiler_oracles/ArchivedRoutes.kt) agreed with Full with all optimizations enabled and all disabled. Inverting the class ID check reproduced `String` instead of `String[][]` on both compilers. This focused result leaves the campaign score unchanged.

At `9cf0ff11`, two more overloads lost array dimensions when the array itself was nullable. K2's `isArray()` excludes `Array<Long>?` and `Array<Boolean>?`. Checking both array predicates restored `Byte[][][]` and `Short[][][]` on the methods and `Float[][]` and `long[][]` on their parameters. Both compilers reproduced the error and the fix with passes on and off.

When an interface `val` and a superclass `var` have the same type, Full 2.4 selects the mutable property. Full 2.5 can select the interface property and still read annotations from the superclass getter if the interface getter has a binary annotation. At `1777b518` the [frozen reader](../integration/compiler_oracles/OwnerReader.kt) saw superclass annotations on the property and on an unmarked getter in both the [interface-first class and its child](../integration/compiler_oracles/MethodOwners.kt). Resolving the property and getter separately matched both versions of Full with all passes enabled and all disabled.

At `53fdc02a`, 40 of 256 inherited members differed on Kotlin 2.5.0. JVM lookup prefers a matching [abstract superclass method](../integration/compiler_oracles/MethodParents.kt) to an interface method. When their descriptors differ, a generated getter bridge can copy annotations from the superclass `var`. The [reader](../integration/compiler_oracles/OwnerReader.kt) caught both errors with passes enabled and disabled. After the fix, all 256 rows matched Full across source, indexed and unindexed dependencies and incremental rereads on both compilers in both settings (4,096 comparisons).

A private annotation or class literal keeps the row in its declaring provider. At `ddb53dbe`, 20 of the 256 rows then differed on 2.5.0 even without changing the dependency. Rebinding lost the distinction between an interface default and a superclass implementation. Retaining that distinction fixed [method modality and getter selection](../core/src/test/kotlin/io/heapy/reflekt/ProjectedMemberTest.kt) in clean, binary and incremental runs.

At `63f6d979`, swapping [annotated parents](../integration/binary-members/HiddenLabels.kt) still changed 28 of 256 rows on 2.5.0. The installed parent supplies property annotations, while the child's bridge retains its original method, accessor and parameter annotations. After recovering missing bridge metadata, [both frozen binaries](../integration/binary-members/Bridges.kt) matched Full in both swap directions and with their original parents, with passes enabled and disabled on both K2 versions. [Core tests](../core/src/test/kotlin/io/heapy/reflekt/BridgeAnnotationsTest.kt) distinguish Kotlin's expanded repeats from explicit JVM containers.

At `72c69aec`, adding a second interface made a merged abstract property hide the class providing the getter. Of 384 rows with a private annotation, four differed after a clean build and 12 after replacing the parent on 2.5.0. [Retaining the concrete row](../core/src/main/kotlin/io/heapy/reflekt/metadata/linking/MemberLinker.kt) fixed the [three-parent case](../core/src/test/kotlin/io/heapy/reflekt/ProjectedMemberTest.kt). All 9,216 comparisons matched Full across public and private annotations, source, binary and swapped parents, both K2 targets and both optimization settings.

The [incremental fixture](../integration/binary-arguments/Query.kt) calls two `poll(Int)` JVM overloads that differ only by return descriptor. Four inherited properties vary the annotation flags on their declaration and getter independently. All 24 clean and edited comparisons matched Full across the three JVM default modes, source and unindexed library inputs, and both K2 versions.

At `8a64e433`, inherited Java arrays exposed `out` where Full reported invariant elements. K2 marks each flexible array dimension. [Rebuilding those projections](../compiler/src/commonMain/kotlin/io/heapy/reflekt/plugin/generation/GenericTokens.kt) preserves explicit Kotlin `in` and `out`, including a projected array supplied as a Java type argument. The [binary probe](../integration/compiler_oracles/ArrayViews.kt) matched all 24 signatures and invoked the Java vararg on both K2 versions with passes on and off. Mutating either the marker test or the emitted variance changed the application output on both compilers.

The [Java parent](../integration/binary-members/ArrayParent.java) also declares wildcards. Full makes `Comparable<? super T>` invariant at the use site because Kotlin's `Comparable` already declares `in`. It keeps `List<? extends T>` projected. [Walking the original Java type](../compiler/src/commonMain/kotlin/io/heapy/reflekt/plugin/generation/InheritedTypes.kt) stops at `T`, preserving the Kotlin argument. In a 681-row binary comparison, differences fell from 196 to six on 2.4.21 and from 192 to ten on 2.5.0. Format 42 resolved the six substitutions in Kotlin signatures or bounds. Repeating with source and binary parents left only the ten [F22](library-bugs.md#kotlin-reflect) cases per path on 2.5.0.

The [projection probe](../integration/compiler_oracles/ProjectionViews.kt) distinguishes nested, mutable and explicit Java types, including method bounds. The [parent edit](../integration/binary-members.sh) changes `List<out T>` to `java.util.List<out T>` without changing the JVM descriptor. A broader local sweep compared 700 Kotlin rows across two compiler versions, source and indexed binary parents, passes on and off, with and without Full on the application classpath. All 11,200 rows matched the corresponding Full build.

At `4a1a0f98` the [reduced Java signature](../integration/compiler_oracles/platform/Full0.kt) reported four nullable types on both compilers. Full reported none. [Resolving each inheritance edge](../compiler/src/commonMain/kotlin/io/heapy/reflekt/plugin/generation/InheritedTypes.kt) clears Java platform nullability before substituting Kotlin arguments. [The mixed hierarchy](../integration/compiler_oracles/PlatformTypes.kt) checks that written question marks survive in nested arguments, arrays and bounds. A 606-row sweep with source and binary parents went from 497 differences per path to zero on 2.4.21 and ten [F22](library-bugs.md#kotlin-reflect) cases on 2.5.0.

[Java invocation](../integration/binary-members/PlatformCalls.kt) checks the JVM slot separately from the visible Kotlin type. Plain, enhanced, nullable and type-variable `Integer` slots accept null and reject a `Byte`. A primitive `int` slot rejects null and widens a `Byte`. Check both `call` and `callBy` with and without Full installed.

The [generic slot fixture](../integration/binary-members/GenericSlots.kt) checks a specialized interface and a superclass that supply the same JVM descriptor. The compiler and linker must accept the declaring class as a receiver and reject unrelated implementations before entering their bodies. Both compiler versions previously accepted 36 invalid calls through an abstract superclass. Swap `String` and `CharSequence` under a frozen child in both directions. Check that the selected getter and writer agree on the Kotlin type while accepting erased JVM arguments. For four inherited defaults, check that a target failure crosses one `InvocationTargetException` boundary. Assert the [F3 default-stub failure](library-bugs.md#kotlin-reflect) separately.

When a Kotlin parent and child were compiled together at `39282863`, 51 of 130 [array calls](../integration/scenarios/ArrayArguments.kt) and 78 of 240 [numeric calls](../integration/scenarios/numbers/Arguments.kt) differed from Full on each K2 version. An inherited `Array<T>?` can accept `Object[]` even when the child exposes `Array<String>?`. A parameter declared with `T : Int?` still takes a boxed Integer after substituting `Int`. Checking the projected type could reject a valid argument before a default, run a default for a rejected call or misclassify a target exception.

[Parameter layout](../compiler/src/commonMain/kotlin/io/heapy/reflekt/plugin/analysis/ParameterLayout.kt) now retains both JVM descriptors. All 370 cases matched Full with source, indexed and reread parents on both K2 versions with all passes enabled or disabled. The [incremental history](../integration/query-history.sh) at `88a77921` changes the bounds and restores them while the visible types stay fixed. Only the query recompiled on a child edit. Both files recompiled on each parent edit. All four states per compiler matched a clean build byte for byte and agreed with Full on default counts and results.

For [omitted varargs](../integration/scenarios/ArrayArguments.kt), 48 of 80 calls in each layout passed the wrong array class at `88a77921` against Full 2.4.21. The [binder](../core/src/main/kotlin/io/heapy/reflekt/invocation/ArgumentBinder.kt) now allocates a fresh array from the projected type when the parent has a wider slot. Supplied arrays retain their identity and explicit defaults still run. [Full 2.5.0](library-bugs.md#kotlin-reflect) uses an erased or primitive array in 42 cases (F15).

At `89e547c3`, a method bound such as `U : T` with `T = Array<String>` still lost the component in joint source builds. The [token emitter](../compiler/src/commonMain/kotlin/io/heapy/reflekt/plugin/generation/GenericTokens.kt) now follows array bounds through each dimension. All 24 source discrepancies in 60 bound checks disappeared on each K2 version. All 140 results agreed across layouts and compilers. The [history](../integration/query-history.sh) at `04338af0` changed `String[][]` to `CharSequence[][][]` and back under an unchanged `Object[]` descriptor. Return metadata, actual empty arrays and class files matched fresh builds at each step.

On a [raw Java parent](../integration/binary-members/RawParent.java), even an independent `<N extends Number>` method exposes `Number` where `Parent<Object>` retains `N`. K2 gives both parents the same IR type. [Reading the raw marker in FIR](../compiler/src/commonMain/kotlin/io/heapy/reflekt/plugin/analysis/TypeAnalyzer.kt) distinguishes them in Java sources and JARs. The [array probe](../integration/binary-members/RawArrays.kt) checks recursive bounds and calls through both paths. The [collection probe](../integration/compiler_oracles/RawViews.kt) also checks wildcards and Kotlin relays.

In an 801-row local comparison against Full, differences per layout fell from 319 to zero on 2.4.21 and from 301 to 41 on 2.5.0. Source and binary Kotlin parents gave the same answers with optimizations on and off. The remaining rows involved [F22 and F23](library-bugs.md#kotlin-reflect). Full retained a class variable in 16 method bounds and reported `Any?` for 27 array components. Two rows exhibited both. Reflekt preserves the substituted bound and JVM component type.

A [Kotlin declaration inherited through Java](../integration/compiler_oracles/KotlinRelays.kt) needs two separate decisions. Strip platform nullability before substituting into `T?`. Through a raw intermediary, erase method variables while retaining written Kotlin question marks. In 588 cases with source and binary parents and passes on and off, differences per layout fell from 166 to one on 2.4.21 and from 183 to 52 on 2.5.0. The remaining differences concern [array components](../integration/binary-members/RelayArrays.kt) (F23 and F24). Three raw-parent mutations and four Kotlin relay mutations each changed a public result on both compilers in targeted runs.

Across 801 Java and 588 Kotlin cases the remaining discrepancies involve [Full method bounds and array components](library-bugs.md#kotlin-reflect) (F22–F24). With the `b836952c` compiler, all 330 [generated signatures](generative-testing.md#declaration-controls) matched Full on both K2 versions with source and binary parents.

The [writer probe](../integration/binary-members/WriterViews.kt) swaps a field with a protected setter that transforms its argument. Both directions check the declaration, child and grandchild, including positional writes, named writes and revocation. A private setter stays restricted even though its inherited visibility is `null` on 2.4.21 and `PRIVATE` on 2.5.0. With no JVM method, [accessor annotations](../integration/binary-members/FieldSlots.kt) are empty. Full 2.5.0 can throw when reading the setter argument ([F25](library-bugs.md#kotlin-reflect)).

In 70 local property cases, source, binary and reread queries matched Full on 2.4.21. All 15 differences per layout on 2.5.0 were F25. A separate 240-row access comparison with a replaced parent retained only the 16 known default-call differences per layout ([F6](library-bugs.md#kotlin-reflect)). Five targeted mutations in parameter naming and annotation selection each changed [application values](../integration/compiler_oracles/MethodParameters.kt) on both compilers.

With all optional passes off, the [source history](../integration/visibility-history.sh) changes a private field to a private setter with an annotated input, then a protected default setter and back to the field. On both K2 versions only the base and child recompiled after each edit. The original query retained its six REPORT sites. Incremental values, bytecode and provider hashes matched separate clean builds and the restored provider bytes matched the original.

At `c01ffd46` the [K2 history](https://github.com/Heapy/reflekt/actions/runs/52774608772) replayed the initial build and 22 edits per compiler with seed 2501. Both expected failures per history matched clean diagnostics and preserved the last good application. Offline checks reproduced all 138 reports for invalidation, incremental outputs and clean outputs.

The [K2 matrix](https://github.com/Heapy/reflekt/actions/runs/52559488172) at `801323c5` passed the [query histories](../integration/query-history.sh) and [binary swaps](../integration/binary-members.sh) on [2.4.21](https://github.com/Heapy/reflekt/actions/runs/52559488172/job/162626928288) and [2.5.0](https://github.com/Heapy/reflekt/actions/runs/52559488172/job/162626928202). Both [2.4.21](https://github.com/Heapy/reflekt/actions/runs/52559488172/job/162626928214) and [2.5.0](https://github.com/Heapy/reflekt/actions/runs/52559488172/job/162626928266) also matched the controls with each of the six optional passes disabled separately and all six disabled together.

### 5. Gradle TestKit

[Checklist](roadmap.md#gradle-testkit)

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

## P0 · Runtime reliability

[Run the concurrency and retention checks](../integration/concurrency/README.md) to reproduce the runtime CI jobs, including the deliberate retention controls.

### 6. Concurrency

[Checklist](roadmap.md#concurrency)

The [core stress job](https://github.com/Heapy/reflekt/actions/runs/52241884539) ran 44 Lincheck scenarios, four JCStress publication tests and 64 cycles each of re-entry and retry. The current run includes a fifth publication test for retained handles. `jcstress_outcomes` records each legal result separately, including zero counts. A missing test, an empty sample or a forbidden result fails the run. The same grant and cache actors also run in both controlled orders. All four before/after witnesses are mandatory even when a free-running fork happens to observe only one ordering.

### 7. Memory retention

[Checklist](roadmap.md#memory-retention)

Current probes count queue deliveries for receivers, loaders and their `payload.Owner` classes. Each negative control must fail on the selected reference alone and reclaim it after releasing its handle. A JVM-wide class-unload counter corroborates the queue evidence. It cannot identify individual payloads.

The [JDK 25 enum bridge check](https://github.com/Heapy/reflekt/actions/runs/52706508987/job/163120339468) at `478bd058` lost its configured provider. Its context loader inherits the service and defines no anchoring class. Forcing collection after `setChangeAccess` reproduced the failure on JDKs 17 and 25. The [fixture](../core/src/test/kotlin/io/heapy/reflekt/ResolverBoundariesTest.kt) now verifies scope identity through the final assertion. Both JDKs passed 20 forced collections and 20 controls each at `d24db2df`.

The heap check compares medians of windows 6–10 and 16–20. Its 512 KiB limit spans 500 loaders and 500,000 receivers. Growth at every post-warmup observation also requires investigation. A pass cannot exclude smaller, irregular leaks or attribute growth to a particular class.

At `646b0741` the [Kotlin 2.5.0 job](https://github.com/Heapy/reflekt/actions/runs/52541462888/job/162560104583) reclaimed every tracked object and unloaded 22,000 classes. Heap use grew at every observation after warmup, with a median increase of 11,584 bytes. The diagnostic rerun reached a plateau. One of ten local JDK 17 runs reproduced the trend. In two separate histogram runs, strings and byte arrays accounted for 8,616 of 9,416 and 14,296 of 15,008 additional bytes between windows 6 and 20.

[Retention and its three controls](../integration/runtime_stress.py) now use `-Xbatch` to finish JIT work synchronously. In 12 alternating pairs the median number of flat or decreasing steps rose from three to six out of 14. Both groups passed. The separate race workload keeps background compilation. Local consumer runs at `b836952c` with this harness passed on 2.4.21 and 2.5.0 with median growth of 12,888 and 12,832 bytes. Inspect `summary.json` for the queue counts and all 20 heap samples.

The [Linux rerun](https://github.com/Heapy/reflekt/actions/runs/52548700888) at `f71a1082` passed. Kotlin 2.4.21 recorded 12,888 bytes of growth with five flat or decreasing steps and 2.5.0 recorded 12,768 bytes with seven. Each run reclaimed one million receivers, 1,000 loaders and 1,000 owners, unloaded 22,000 classes and passed 32 races and 516 suspensions.

### 8. Failure injection

[Checklist](roadmap.md#failure-injection)

[Reproduce](contributing.md#checking-provider-failures) · [CI results](https://github.com/Heapy/reflekt/actions/runs/52066946746)

On each K2 target, 11 scenarios run in separate JVMs under each of three policies. Removing the injected provider from the failed-registration case makes the expected `LinkageError` disappear and the test fails. [Core tests](../core/src/test/kotlin/io/heapy/reflekt/IndexPublicationTest.kt) also hold onto the failed registration sink and check that it cannot expose or retain a partial entry.

## P1 · Generated code

### 9. Structural bytecode verification

[Checklist](roadmap.md#structural-bytecode-verification)

The [verification driver](../integration/verify_bytecode.py) checked 25 STRICT and 41 REPORT classes per compiler, including 19 and 33 synthetic classes respectively. Both [stress jobs](https://github.com/Heapy/reflekt/actions/runs/52241854129) passed the method and constant-pool checks. A missing frame and a wrong frame each failed verification locally.

The [packaged JMH run](https://github.com/Heapy/reflekt/actions/runs/52261380047) at `6e98bcef` covered nine methods per K2 target. Replaying the archived classpaths reproduced the ASM and JMH reports. The three dynamic paths each contained one argument array and one boxing site. On both versions the GC profiler measured 32 B/op for `findAndConstruct` and 16 B/op for `findAndInvoke` and `liteInvoke`. The three static paths in each mode had no allocation sites and measured below 0.000004 B/op. These are whole-call measurements. ASM counts alone cannot determine what the JIT eliminated.

### 10. IR and bytecode golden tests

[Checklist](roadmap.md#ir-and-bytecode-golden-tests)

The [goldens](../integration/bytecode/golden.json) and [verifier](../integration/golden.py) keep JVM and IR expectations together. The archive checks on [2.4.21](https://github.com/Heapy/reflekt/actions/runs/52651958965/job/162943760858) and [2.5.0](https://github.com/Heapy/reflekt/actions/runs/52651958965/job/162943760901) caught a missing `constructionFailure` call in the expected constructor traces. Both K2 versions added exactly that call before throwing in STRICT and REPORT. The packaged verifier passed both versions with the reviewed traces at `85f71e28`. Replacing the receiver load or dropping the access check must fail.

## P1 · Real consumers and compatibility

### 11. Ecosystem fixtures

[Checklist](roadmap.md#ecosystem-fixtures)

[K2 verification](https://github.com/Heapy/reflekt/actions/runs/52073899671) · [Android and Native Image](https://github.com/Heapy/reflekt/actions/runs/52073924424)

After publishing the local fixtures, run `python3 integration/ktor.py --kotlin 2.5.0 --mutate` and `python3 integration/ktor/serialization.py --kotlin 2.5.0`. Repeat with `2.4.21`. Compare the responses in `build/ktor-<version>/summary.json`. The two compilers, four engines and two loading modes cover 208 HTTP responses. The harness must reject all eight replacements of generated adapters with ordinary bytecode.

Run `integration/check.sh` for JVM behavior and [Android bytecode checks](../integration/closed_bytecode.py). Changes to the closed application or its toolchain run the [application assertions](../integration/app/src/main/kotlin/Rpc.kt) on Android API 26 for both Kotlin versions in pull requests and on pushes to `master`. Dispatch `Closed JVM application` to cover API 26, API 36 and Native Image. Each artifact includes the toolchain, input digests and output sizes. A missing indexed handler must fail before the application prints its success marker.

After a [stalled ADB shell](https://github.com/Heapy/reflekt/actions/runs/52613885667/attempts/1), the [ART runner](../integration/android-art.sh) bounds each boot probe and reconnects only the selected emulator after consecutive transport failures. The 180-second boot deadline, API check and single application execution remain in force. [Android APIs 26 and 36 and Native Image](https://github.com/Heapy/reflekt/actions/runs/52636277907) passed on both Kotlin versions at `257244d7`.

### 12. Compatibility matrix

[Checklist](roadmap.md#compatibility-matrix)

The [consumer matrix](https://github.com/Heapy/reflekt/actions/runs/52082474479) completed all 15 jobs. The [pairwise plan](../integration/compatibility/matrix.py) covers 91 feasible pairs in 11 stable rows. Its report lists excluded and unscheduled combinations. Removing a necessary row fails validation. The [Android lanes](../.github/workflows/closed.yml) exercise both API levels on a manual run. Cancelled jobs on later revisions still require a rerun.

At `1777b518`, 32 jobs passed in the [first quality run](https://github.com/Heapy/reflekt/actions/runs/52492185464/attempts/1). GitHub could not assign the two macOS 26 ARM64 jobs in [four attempts](https://github.com/Heapy/reflekt/actions/runs/52492185464/attempts/4). Local macOS 27.3.1 replay used the pinned JDK archives for OpenJ9 21 with Gradle 9.9.4 and Kotlin 2.4.21, and GraalVM 17 with Gradle 8.14 and Kotlin 2.5.0. In each row the edited JAR differed from the initial JAR and matched both cache restoration and a clean rebuild.

For runner shortages, dispatch `gh workflow run compatibility.yml --ref master -f appleImage=xcode-27` while the candidate is still at the branch head. The [quality workflow](../.github/workflows/quality.yml) accepts the same option. Check the two ARM64 rows in `compatibility-plan`. All row indices and JDK checksums must match the default plan. At `9cf0ff11`, all [quality jobs](https://github.com/Heapy/reflekt/actions/runs/52531461470) passed with Xcode 27 after retrying the unassigned ARM64 OpenJ9 job.

Both pinned rows passed locally against the `58e4111b` publications. OpenJ9 21 and GraalVM 17 each produced matching edited, cached and clean JARs. At `59820d5b` the [hosted campaign](https://github.com/Heapy/reflekt/actions/runs/52651997327) passed 37 jobs. Neither Apple job acquired a runner in three attempts.

At `c01ffd46` the [portable workflow](https://github.com/Heapy/reflekt/actions/runs/52775509841) passed JVM, JS, Wasm and Linux x64 on both compilers. [Kotlin 2.5.0](https://github.com/Heapy/reflekt/actions/runs/52775509841/job/163373740274) and [2.4.21](https://github.com/Heapy/reflekt/actions/runs/52775509841/job/163373640366) passed the published catalog tests on macOS and the iOS simulator and linked the iOS device binary. The [shrunk Android app](https://github.com/Heapy/reflekt/actions/runs/52774667682) passed on API 26 and 36. Three hosted macOS compatibility jobs never acquired a runner. Local ARM64 consumers used the pinned OpenJ9 21 and GraalVM 17 archives. Each edit changed the JAR. Cache restoration and a clean rebuild reproduced the edited digest.

## P1 · Performance and architecture

### 13. Performance regressions

[Checklist](roadmap.md#performance-regressions)

At `257244d7` the [reader](https://github.com/Heapy/reflekt/actions/runs/52636330848) missed `TripleInvoker.invokeTriple`. Replaying all 16 processes with `60f25d1e` recovered the measurements. The [next hosted run](https://github.com/Heapy/reflekt/actions/runs/52652024217) at `59820d5b` passed and reproduced the caller counts offline. HotSpot 17 inlined the body at one receiver (16 B/op). At 32, 256 and 1,024 receivers, dispatch stayed virtual and Lite fell from 64 to 32 B/op in every case.

At `59820d5b` the [standard run](https://github.com/Heapy/reflekt/actions/runs/52652029056) met 281 of 319 budgets. Ten missed and 28 were uncertain. Fetch and offline replay of all nine suites produced identical assessments. The compressed 500-class index fell from 2,277.36 to 1,071.52 KiB. Clean Kotlin overhead fell from 2,433 to 1,509 ms and from 2,023 to 1,133 ms. The runtime measured 243.61 KiB against the 200 KiB advisory target.

Four time checks missed. Retained `invoke` took 6.61 → 7.44 ns with Reflekt and 6.72 → 7.41 ns with Lite. Lite `read` took 4.19 → 4.56 ns and Lite `metadata` 0.97 → 1.17 ns. The other six misses were JMH GC increases below 0.000006 B/op. Lite `findAndConstruct` and rotating `invoke` passed on this host. Keep those readings separate from the earlier repeats.

The [standard campaign](https://github.com/Heapy/reflekt/actions/runs/52706533470) at `478bd058` met 264 of 319 budgets. Fetch and offline replay of all nine suites agreed on 26 misses, 28 uncertain results and one incomparable result. The compressed index fell from 2,277.36 to 1,070.97 KiB. Clean Kotlin overhead fell from 1,949 to 1,245 ms, but accounting for drift in the Full control changed the conclusion from met to uncertain. The runtime measured 284.83 KiB. With Full present, dispatch first use rose from 192.61 to 345.19 ms and default calls rose from 15.23 to 30.23 ns at one receiver and 24.13 to 43.89 ns at 32.

The [private handle job](https://github.com/Heapy/reflekt/actions/runs/52706533470/job/163118216909) missed eight of 36 checks. Against the post-split baseline `ab723b11`, retained `invoke` took 4.78 → 5.32 ns for Reflekt, 4.63 → 5.17 ns with Lite and 4.77 → 5.41 ns with Full. Lite `read` rose from 3.08 to 3.27 ns. The other four misses were JMH GC figures. Both sides reported 16 B/op for `invoke` in the independent caller counters. The [single-receiver run](https://github.com/Heapy/reflekt/actions/runs/52706533470/job/163118217098) also missed Lite pair invocation at 16 threads (24.12 → 25.75 ns) and six JMH GC budgets.

Local Linux x64 JDK 17 diagnostics compared `b454b27f` with `7acf1e06` on Kotlin 2.5.0. Reserving one [caller metadata bit](../core/src/main/kotlin/io/heapy/reflekt/invocation/GeneratedFunction.kt) improved all three private handle pairs. Full read took 3.316 → 2.402 ns and invoke 3.470 → 2.779 ns. Lite read took 3.020 → 2.217 ns and invoke 3.293 → 2.723 ns. Allocation stayed at 0 B/read and 16 B/invoke. First use across eight fresh JVM pairs was 275.27 → 277.52 ms. The [standard hosted comparison](https://github.com/Heapy/reflekt/actions/runs/52759445338) at `e2b773b7` passed all 36 private handle budgets against `ab723b11`. Replay verified the caller allocation counters and the JAR digests.

The [default-call comparison](https://github.com/Heapy/reflekt/actions/runs/52706533470/job/163118216937) at `478bd058` missed six of 36 checks and left four uncertain. With Full present, Reflekt `callBy` rose from 15.135 to 30.277 ns for one receiver and from 24.619 to 44.106 ns for 32. All 12 pairs exceeded +5% in both workloads. The unchanged Full control exceeded it in none. Both adjusted intervals missed. The Lite increase from 12.602 to 13.436 ns was uncertain after adjustment.

Full default calls subsequently met both timing budgets in the [primary](https://github.com/Heapy/reflekt/actions/runs/52759437748) and [focused](https://github.com/Heapy/reflekt/actions/runs/52767133870) comparisons. At `e2b773b7` compressed index size fell from 2,277.36 to 1,071.25 KiB and clean Kotlin overhead from 2,170.75 to 1,345.67 ms. Two of 107 checks missed. First use rose from 77.76 to 83.11 ms for the minimal API and 223.97 to 423.87 ms for 32 handlers with Full. Thirteen checks were uncertain.

Against `b3aed5fc`, Linux JDK 17 diagnostics reproduced slower Lite calls on one receiver and 16 threads at `c01ffd46` (21.86 → 23.21 ns/op, 12 paired forks). After [moving caller checks to the layout](../core/src/main/kotlin/io/heapy/reflekt/invocation/ArgumentBinder.kt) all eight pairs improved at both 16 threads (22.02 → 21.08 ns/op) and one thread (2.65 → 2.57 ns/op). Repeat the standard comparison on the integrated revision.

The minimal API’s first constructor call bootstrapped separate lambda factories for index publication. In 120 Linux JDK 17 groups rotating all six execution orders, the [same first-use workload](../integration/api-benchmarks/src/main/java/perf/FirstUse.java) took a median 41.75 ms at `b3aed5fc`, 46.03 ms at `23d2d181` and 44.09 ms with [ordinary initializer classes](../core/src/main/kotlin/io/heapy/reflekt/index/Registry.kt). The paired mean improvement was 1.86 ms (95% interval 0.82–2.90 ms). The comparison with the original remained inconclusive at +5%.

[Primary](https://github.com/Heapy/reflekt/actions/runs/52648676881), [focus](https://github.com/Heapy/reflekt/actions/runs/52648682172), [handles](https://github.com/Heapy/reflekt/actions/runs/52646368456) and [cache](https://github.com/Heapy/reflekt/actions/runs/52648687562) repeats of the [earlier run](https://github.com/Heapy/reflekt/actions/runs/52636302846) at `257244d7` confirmed three Lite slowdowns. The second runs measured 4.88 → 5.39 ns for `findAndConstruct`, 0.85 → 0.96 ns for `metadata` and 14.77 → 18.54 ns for 32-receiver `invoke`. Five allocation checks missed twice by less than 0.000004 B/op. Of 319 checks, 268 met the budget, eight missed twice, 18 were uncertain and 25 disagreed. Offline replay reproduced the assessment.

On Linux x64 the Lite change at `31993bdc` reduced median `findAndConstruct` time by 16.9% and `metadata` time by 14.1% against `a0a6471b`. Both improved in all eight alternating HotSpot 17 fork pairs. Against `b3aed5fc`, medians fell 3.7% and 1.0%. The 32-receiver `invoke` cost rose 11.4% despite a drop from 56 to 32 B/op. On ARM64 macOS, `a0a6471b` was 12.9% faster than the original on that dispatch test. These are host diagnostics. Repeat the affected standard workloads on the same candidate.

On Linux x64, eight alternating HotSpot 17 fork pairs compared `6b0614a5` and `5b9c8415`. For Lite `Receivers.invokePair`, median time fell from 18.55 to 13.81 ns/op with 32 receivers and one worker, and from 69.23 to 60.21 ns/op with 256 receivers and 16 workers. All 16 pairs fell from 64 to 32 B/op. These diagnostics isolate the scalar body. The release gate uses the original baseline and the full standard profile.

At `39282863` the [strict comparison](https://github.com/Heapy/reflekt/actions/runs/52567319027) missed the gate. Fetch and offline replay of all nine suites agreed before and after the [primary](https://github.com/Heapy/reflekt/actions/runs/52583898043), [focus](https://github.com/Heapy/reflekt/actions/runs/52583906840), [handles](https://github.com/Heapy/reflekt/actions/runs/52583915200) and [cache](https://github.com/Heapy/reflekt/actions/runs/52583924372) repeats. Of 287 repeated checks, 217 passed twice, 18 missed twice, 16 remained uncertain and 36 disagreed. All 32 others passed once. The 500-class compressed index shrank 53.0% (2,277.36 → 1,071.19 KiB). Clean Kotlin overhead fell 47.2% and 40.9%. The minimal runtime measured 226.98 KiB.

The [two-slot change](architecture.md#invocation-boundaries) cut caller allocation from 56 to 32 B/op in Lite dispatch. Lookup and invocation took 45.56 → 55.80 ns/op on the first host and 13.99 → 12.73 on the second. Keep both results. Repeated time misses affected Lite metadata, Lite and Full private property reads and Lite three-slot calls at 32 receivers (1, 4 and 16 workers) and 256 receivers (4 and 16 workers). The remaining ten misses were JMH GC allocation checks. Keep the independent caller counts visible.

The [extended assessment](contributing.md#replaying-one-candidate) reproduced all 319 decisions at both `646b0741` and `1777b518`. Each includes 330 catalog measurements, 204 build measurements and 16 JIT profiles. At `646b0741` opening all 1,024 one-method classes reduced [live heap](https://github.com/Heapy/reflekt/actions/runs/52541472478) from 14,801 to 8,825 KiB. Clean [in-process RSS](https://github.com/Heapy/reflekt/actions/runs/52541481326) was inconclusive on both compilers. [Post-R8 DEX](https://github.com/Heapy/reflekt/actions/runs/52541498404) grew by 16,988 bytes on each. These observations inform the review without changing the gates.

At `646b0741` the [strict comparison](https://github.com/Heapy/reflekt/actions/runs/52541463811) recorded 251 passes, 27 misses and 41 uncertain results. With 32 receivers on one worker, Lite `invokePair` rose from 19.42 to 28.71 ns/op at 64 caller B/op. This workload takes a receiver and two arguments.

The [strict comparison](https://github.com/Heapy/reflekt/actions/runs/52492233026) at `1777b518` failed. [Replaying all nine suites](contributing.md#replaying-one-candidate) reproduced 319 decisions across the ten budget jobs. Of these, 242 met the target, 29 missed and 48 were uncertain. The 500-class compressed index fell from 2,277.36 to 1,070.46 KiB (53.0%) and clean Kotlin overhead from 2,445.42 to 1,414.75 ms (42.1%). The minimal runtime was 214.31 KiB, 14,649 bytes over the advisory target.

The primary job alone had 82 passes, 13 misses and 12 uncertain results. Both Reflekt and Reflekt Full default calls rose from 24 to 40 B/op on the caller thread. Reflekt Lite missed the time budget for metadata and three dispatch operations. Finding and invoking a member took 18.39 → 24.47 ns/op. Bare Reflekt first use rose from 83.92 to 86.99 ms with an interval crossing the 5% limit. The [next primary run](https://github.com/Heapy/reflekt/actions/runs/52521987796) includes the binder change and uses a different revision.

The [application comparison](https://github.com/Heapy/reflekt/actions/runs/52492274718) at `1777b518` used one runner for all five engines. Times are ns/op with 95% intervals across fork means. Allocation is per operation. First use is the median in fresh JVMs. These results precede the binder change below.

| Engine | Call | Call B/op | Default call | Default B/op | First use, ms |
|---|---:|---:|---:|---:|---:|
| Full | 25.56 ± 4.05 | 104 | 71.98 ± 2.82 | 80 | 380.24 |
| Lite | 24.91 ± 4.56 | 104 | 129.38 ± 0.84 | 232 | 248.87 |
| Reflekt | 4.27 ± 0.65 | 16 | 19.86 ± 0.31 | 40 | 117.97 |
| Reflekt Lite | 3.67 ± 0.85 | 16 | 19.35 ± 0.29 | 40 | 126.62 |
| Reflekt Full | 4.31 ± 0.68 | 16 | 20.17 ± 1.06 | 40 | 146.07 |

The [standard JVM matrix](https://github.com/Heapy/reflekt/actions/runs/52492264973) at `1777b518` reproduced all 248 rows from raw JMH data and launch records. These are one-thread means in ns/op with 95% intervals across three fork means. Each fork ran four warm-up iterations and six one-second measurement iterations. Reflekt Lite uses the indexed adapter.

| Operation | Full | Lite | Reflekt | Reflekt Lite |
|---|---:|---:|---:|---:|
| Call with no arguments | 8.69 ± 0.07 | 9.20 ± 0.04 | 4.05 ± 0.04 | 3.62 ± 0.04 |
| Generic signature | 4.27 ± 0.02 | 487.86 ± 5.27 | 8.73 ± 0.02 | 7.45 ± 0.03 |
| Suspend call | 108.45 ± 4.60 | 599.84 ± 23.70 | 76.25 ± 9.99 | 75.97 ± 5.09 |
| Find and invoke, 32 receivers | 100.00 ± 3.20 | 137.19 ± 2.38 | 61.45 ± 3.93 | 62.64 ± 4.77 |

The generic probe favors Full. The separate annotation search took 14.17 ± 0.29 ns/op with Full and 6.90 ± 0.07 with Reflekt. No Lite comparison was collected for that operation.

The [handle comparison](https://github.com/Heapy/reflekt/actions/runs/52492233026) and [repeat](https://github.com/Heapy/reflekt/actions/runs/52501037784) paired `ab723b11` with `1777b518`. Of 36 checks, 27 met the budget twice, three were uncertain twice and five disagreed. Reflekt Lite invocation missed the GC allocation budget twice (16.00003985 → 16.00004185 and 16.00002152 → 16.00002193 B/op). Caller allocation stayed at 16 B/op. Both counters count toward acceptance.

The [cache repeat](https://github.com/Heapy/reflekt/actions/runs/52512988433) at `1777b518` reproduced 69 passes, 16 uncertain results and three misses across 108 checks. The remaining 20 disagreed. With 32 receivers and four threads, Reflekt Lite pair invocation rose from 47.708 to 55.665 ns/op and from 31.402 to 39.268 ns/op. The same case and the 256-receiver, 16-thread case missed the GC budget twice while every paired caller measurement stayed at 64 B/op.

Across 36 warm checks at `1777b518`, the [focus repeat](https://github.com/Heapy/reflekt/actions/runs/52517891447) reproduced 21 passes, two uncertain results and four misses. Nine disagreed. JMH GC measured a 16 B/op increase in Reflekt and Reflekt Full default calls twice. Reflekt Lite dispatch lookup and invocation missed both time and GC budgets twice (18.48 → 24.70 and 43.64 → 56.84 ns/op). This subset has no caller allocation counter.

[Replay all three repeats](contributing.md#replaying-one-candidate) with `--repeat handles=52501037784 --repeat cache=52512988433 --repeat focus=52517891447` alongside the nine original runs. Fetch and offline replay produced identical assessments. Of 319 checks, 180 had two measurements. The paired decisions were 117 passes, 21 uncertain, eight repeated misses and 34 disagreements. The other 139 checks retain their original decisions.

[Paired comparisons](https://github.com/Heapy/reflekt/actions/runs/52268780864) at `df20b3f2` compare each workload on its own host with `b3aed5fc`, except the handle control at `ab723b11`. Replaying nine completed groups reproduced 213 decisions. Adapters, generic calls and misses met all of their targets. The other six groups had misses or inconclusive results. With 256 receivers and 16 threads, Reflekt Lite pair invocation rose from 77.304 to 106.204 ns/op. Caller allocation stayed at 64 B/op while the JMH GC counter rose from 64.00008108 to 64.00011105 B/op. Both measurements remain in the report. In the focused dispatch workload a default call rose from 20.598 to 24.577 ns/op with Reflekt and 16.573 to 23.712 with Reflekt Lite. The primary job failed during aggregation and supplies no overall verdict.

The [primary run](https://github.com/Heapy/reflekt/actions/runs/52390094763) compared `b3aed5fc` with `ab4d4603`. Replaying the archives reproduced 107 decisions. Of these, 84 met the budgets, 17 missed, five were uncertain and one was incomparable. The default call rose from 24 to 40 B/op for Reflekt and Reflekt Full. Both the calling thread and JMH GC counters detected the increase.

For 500 classes the compressed index shrank from 2,277.36 to 1,070.46 KiB (53.0%). Clean Kotlin overhead fell from 2,757.83 to 1,520.33 ms (44.9%). The minimum runtime grew from 193.99 to 213.23 KiB, exceeding the advisory target by 13,546 bytes.

The [repeat](https://github.com/Heapy/reflekt/actions/runs/52459415265) confirmed the default-call allocation increase. Across the two runs 75 decisions met the target twice, 11 missed twice, 19 disagreed and two remained uncertain.

Locally, HotSpot declined to inline the 383-byte named invocation path at `1777b518`. Moving argument collection into [the binder](../core/src/main/kotlin/io/heapy/reflekt/invocation/ArgumentBinder.kt) left a 117-byte invocation path. With the application held fixed and only the core JAR replaced, `perf.AllocationProbe invokeDefault 1048576 12 8` measured 40 → 24 B/op in every pair for Reflekt, Reflekt Full and Reflekt Lite. Each engine ran 12 alternating pairs of fresh Liberica 17.0.21 JVMs on macOS ARM64 with G1 and a fixed 256 MiB heap. Both allocation controls passed.

The [standard primary comparison](https://github.com/Heapy/reflekt/actions/runs/52521987796) at `057c99ae` met 84 of 107 budgets, missed nine and left 14 uncertain. API default calls met both allocation budgets. Caller bytes stayed at 24 for Reflekt and Reflekt Full and fell from 40 to 24 for Reflekt Lite. All nine misses involved Reflekt Lite. Dispatch `findAndInvoke` took 15.45 → 20.66 ns/op and missed the JMH GC budget despite unchanged caller allocation of 56 B/op. Repeat on the integrated revision.

For 32 rotating receivers at `801323c5`, HotSpot 17 left three virtual calls on the path from the binder to the [pair body](architecture.md#invocation-boundaries). Dispatching the captured slots at `885be069` removed the two array adapters. On macOS ARM64, eight alternating pairs of fresh JMH forks per workload showed median time reductions of 28–36% for cached and lookup-plus-call dispatch across Reflekt and Reflekt Lite. The local host also ran builds. Use these timings for diagnosis only.

The [caller probe](../integration/api-benchmarks/src/dispatch/java/perf/DispatchAllocationProbe.java) independently measured 56 → 32 B/op in all 20 positional pairs. The 30 control pairs were unchanged at 40 B/op for rotating defaults and 16/24 B/op for single-receiver positional/default calls. Each process used G1, a 256 MiB heap and 12 warmup plus eight measured windows of 1,048,576 calls. [Packaged IR](../integration/golden.py) checks the dispatch hint on the exact shared reference. Old and new format 42 providers and runtimes passed all 24 [boundary](../integration/app/src/main/kotlin/PairBoundary.kt) combinations across both K2 versions with and without Full, including current providers with all optional passes off.

The [catalog experiment](https://github.com/Heapy/reflekt/actions/runs/52492238211) paired `b3aed5fc` with `1777b518`. Replaying 1,800 raw JVM observations and GC logs reproduced the summary. Four workloads cover 32 classes with 1 or 64 methods, 256 with 8 and 1,024 with 1. Each edit recompiled one source. The [probe](../integration/profile/HeapProbe.java) loads the class before measuring its first construction, lookup and invocation. The filesystem cache was uncontrolled.

With 1,024 classes and one lookup, Reflekt opened one provider. Median first access was 67.57 → 66.63 ms (95% interval for the change −3.74 to +1.87 ms), versus 184.03 ms for Lite and 221.60 ms for Full. The immediate second lookup slowed from 14.69 to 31.27 µs (95% interval +14.73 to +23.60 µs).

| Process growth in KiB | Original Reflekt | Reflekt | Lite | Full |
|---|---:|---:|---:|---:|
| Live heap after 1 class | 128 | 152 | 491 | 1,952 |
| Live heap after 1,024 classes | 14,801 | 8,825 | 10,812 | 26,741 |
| Metaspace after 1,024 classes | 26,997 | 17,266 | 5,238 | 8,770 |
| Compressed class space within Metaspace | 6,683 | 3,482 | 426 | 821 |

Touching every class opened 1,024 providers. Reflekt used less live heap than Lite or Full and more Metaspace than either. Heap deltas compare full-GC histograms from a separate process. The shallow size of Reflekt objects rose from 1,072 to 1,322 KiB, excluding shared collections and arrays. Metaspace includes compressed class space.

In the [two-daemon run](https://github.com/Heapy/reflekt/actions/runs/52492248982) at `1777b518` each version ran six paired clean builds of 1,000 classes and six one-file edits. The median peak RSS of the Kotlin daemon fell in both phases for the fully indexed application.

| Kotlin | Clean, MiB | Incremental, MiB | 95% interval for clean change, MiB |
|---|---:|---:|---:|
| 2.4.21 | 1,114 → 879 | 1,227 → 981 | −238 to −230 |
| 2.5.0 | 1,156 → 1,019 | 1,200 → 1,074 | −143 to −111 |

Clean-build Gradle peak RSS in that run had intervals crossing zero. The [in-process compiler](https://github.com/Heapy/reflekt/actions/runs/52492244113) at the same revision reduced median clean peak RSS from 1,309 to 970 MiB on 2.4.21 (95% interval −486 to −52 MiB) and 1,134 to 983 MiB on 2.5.0 (−195 to −33 MiB). For a one-file edit the 2.5.0 interval still crossed zero. Use the standard `metadata`, `memory-daemon` and `memory` profiles on a clean checkout in the [measurement workflow](../.github/workflows/performance-audit.yml).

The [large-project run](https://github.com/Heapy/reflekt/actions/runs/52492269633) at `1777b518` used five measured build pairs after five warm-ups and 11 fresh JVMs per case. The narrow configuration indexes one class. The table shows medians. Application JAR size excludes dependencies.

| Classes | Index | Clean Kotlin, ms | One-file edit, ms | App JAR, KiB | First use, ms |
|---:|---|---:|---:|---:|---:|
| 1,000 | Full | 1,277 | 181 | 702.0 | 253.9 |
| 1,000 | All | 3,323 | 273 | 3,013.4 | 82.7 |
| 1,000 | One | 1,398 | 251 | 705.9 | 80.1 |
| 10,000 | Full | 11,136 | 566 | 7,033.2 | 259.6 |
| 10,000 | All | 31,323 | 719 | 30,177.3 | 115.4 |
| 10,000 | One | 12,429 | 618 | 7,037.1 | 78.8 |

The [Android DEX comparison](../.github/workflows/dex-pair.yml) builds the same [dispatch sample](../integration/dex-pair/src/main/kotlin/App.kt) from the current checkout against `b3aed5fc` and the candidate. Both use REPORT, the same stdlib, R8 release settings, mapping output and minimum API 26. The original monolith exported Full, so the sample excludes it from both classpaths. Neither Full nor Lite is passed to R8. On API 26 the candidate must pass and the original must reproduce its [missing `Class.getPackageName` error](https://github.com/Heapy/reflekt/actions/runs/52261390768). Both unmodified DEX files must pass all four inputs on the same API 36 emulator. The [paired run](https://github.com/Heapy/reflekt/actions/runs/52492253884) at `1777b518` reproduced both API outcomes. R8 9.5.35 produced 46,456 → 63,680 bytes on Kotlin 2.4.21 (+37.1%) and 46,572 → 63,796 on 2.5.0 (+37.0%). Both added 163 DEX method IDs. This measurement has no size threshold.

[Eight pairs of C2 profiles](https://github.com/Heapy/reflekt/actions/runs/52492259318) at `1777b518` reproduced the receiver counts, call sites, GC events and allocation counters from the raw archive. For 32 receivers HotSpot declined to inline the Reflekt route at bytecode offset 31. The compiled callee retained a virtual invocation at offset 19. The caller has no inline receiver sample there. These data describe the compiler decision, without attributing timing differences to it.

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

### 14. Architecture checks

[Checklist](roadmap.md#architecture-checks)

[Enforcement and limitations](architecture.md#enforcing-boundaries) · [CI](https://github.com/Heapy/reflekt/actions/runs/52063204715) · [Negative bytecode fixtures](../gradle/architecture/ArchitectureFixtures.java)

The build checks both DevKit outputs and the published runtime graph. Local alias tracking detects IR collection writes inside a method. For semantic equivalence, run `integration/check.sh` separately on both Kotlin versions. Removing an optimization from the controls, bypassing the binder or changing a provider signature without a decision must fail.

### 15. Operation coverage

[Checklist](roadmap.md#operation-coverage)

[Reproduce and replay](contributing.md#checking-coverage-by-operation) · [CI matrices and optimization controls](https://github.com/Heapy/reflekt/actions/runs/52492165039)

The [K2 matrix](https://github.com/Heapy/reflekt/actions/runs/52774608772) at `c01ffd46` replayed all 496 registry entries, including each disabled pass and the clean and incremental histories. Linux and local macOS (`b9908c2a`, same production sources) agreed byte for byte on both matrices, 104 outputs and inventories, 100 bytecode listings and 12 source files. Of 4,464 cells, 4,303 passed. The 38 Reflekt-only DSL cases use explicit expected values. The remaining 123 inapplicable cells concern platform operations without an indexed implementation. Both generated-link checks and the REPORT and STRICT comparisons passed. Replacing `isOpen` with `isSealed` must fail even when both return false.

Both optimization jobs at `82335f4d` rejected the operation token used to prepare a direct `Local::class.objectInstance` read. The [bytecode check](../integration/benchmark_passes.py) now verifies the receiver, annotation read and `INSTANCE` loads in `staticReflection`. With direct invocation disabled it requires the indexed lookup and cast. All seven configurations passed locally at `734a0565` and on [both hosted compilers](https://github.com/Heapy/reflekt/actions/runs/52706508987) at `478bd058`.

| Compiler | Signatures | Platform only | Passed cells | Inapplicable cells | Missing or failed |
|---|---:|---:|---:|---:|---:|
| 2.4.21 | 247 | 20 | 2,144 | 79 | 0 |
| 2.5.0 | 249 | 21 | 2,159 | 82 | 0 |

As a sensitivity check, substituting `Kind.VALUE` for `Kind.CONTEXT` in `indexedContextParameters` changed `[label]` to `[]`. The saved fixture reproduced that mismatch and passed on the unmodified runtime.

## P2 · Release verification

### 16. Published artifacts

[Checklist](roadmap.md#published-artifacts)

The [published consumer tests](contributing.md#checking-publication-contents) caught a [stale format pin](https://github.com/Heapy/reflekt/actions/runs/52241888345) and [two broken Dokka links](https://github.com/Heapy/reflekt/actions/runs/52382121795). The migration now finds the previous format in first-parent history. After the [Pages deployment](https://github.com/Heapy/reflekt/actions/runs/52492165012) at `1777b518`, the live guide, operation registry and format 41 migration page all returned HTTP 200.

On macOS ARM64 at `1777b518` both K2 versions reproduced all 79 publication files by SHA-256 across independent checkouts. Each checkout verified 10,966 local links. Each compiler ran 18 JVM samples, compiled seven portable targets and verified a failed mixed installation followed by a successful format 40 → 41 rebuild. Both passed the published consumer tests on macOS and the iOS simulator and linked the iOS device test binary.

Swapping iOS and Linux metadata or selecting a sources JAR for compilation failed the variant checks. After [macOS 26 runner cancellations](https://github.com/Heapy/reflekt/actions/runs/52492190699), all four [hosted release checks](https://github.com/Heapy/reflekt/actions/runs/52495326377) passed on the same revision using Linux and Xcode 27. These rehearsals publish only to a local repository.

Both [JVM release jobs](https://github.com/Heapy/reflekt/actions/runs/52531467048) at `9cf0ff11` checked format 41 → 42. A local macOS ARM64 rehearsal exposed two harness defects. Run the 2.4.21 deprecation probe in a fresh Gradle process so an earlier invocation cannot suppress the warning. Collect the [sample report](../integration/release/examples.py) across repeated task headers and require one exact total.

At `ac2bd371`, both compiler versions reproduced all 79 files, verified 10,988 links per checkout and passed 18 JVM samples, seven portable builds and the format 41 → 42 migration. Both published consumers passed on macOS and the iOS simulator and linked the iOS device test.

At `58e4111b` independent checkouts reproduced 43 JVM files on Linux and 79 files including portable variants on macOS ARM64. Each checkout verified 11,240 links. Both Kotlin versions passed 18 JVM samples and the format 45 → 46 migration. The published consumers compiled for seven portable targets, passed on macOS and the iOS simulator and linked for iOS devices. Both catalog ABI checks passed locally. The [release rehearsal](https://github.com/Heapy/reflekt/actions/runs/52685889270/attempts/3) at `a0a6471b` passed all four JVM and Apple jobs. [Portable catalogs](https://github.com/Heapy/reflekt/actions/runs/52685321587/attempts/3) passed on Linux and Apple 2.4.21. GitHub could not allocate an Apple 2.5.0 runner in three attempts. The [Pages deployment](https://github.com/Heapy/reflekt/actions/runs/52689270061) at `c6f06c2f` matched ten files at each site root.

The [format 47 rehearsal](https://github.com/Heapy/reflekt/actions/runs/52699470430) at `82335f4d` passed the 46 → 47 migration in both JVM jobs and the 2.5.0 Apple job. All 43 common files matched byte for byte. GitHub could not allocate a 2.4.21 Apple runner in three attempts.

At `268b6c4c` the [Linux JVM jobs](https://github.com/Heapy/reflekt/actions/runs/52710961986) and local macOS ARM64 rehearsals selected `892b8c57` for the 47 → 48 migration. Both Kotlin versions passed the mixed-version rejection checks, upgrade and 18 JVM samples. Independent checkouts reproduced 43 files on Linux and 79 on macOS, with all 43 shared hashes identical across hosts and versions. Each macOS checkout verified 11,367 links. The [fast guide check](../integration/release/test_migration.py) now rejects a stale leading format before release rehearsal. Published consumers passed on macOS and the iOS simulator and linked for devices. The edited, cached and clean outputs also matched on OpenJ9 21 and GraalVM 17. Neither hosted Apple job acquired a runner in three attempts. Candidate acceptance still requires both jobs.

The [48 → 49 rehearsal](https://github.com/Heapy/reflekt/actions/runs/52734129684) at `8eff323f` selected `f3be407b`. Both JVM jobs and macOS with Kotlin 2.5.0 passed. The Kotlin 2.4.21 macOS job never acquired a runner in three attempts. A local macOS ARM64 run on the same revision verified 18 JVM samples, 11,394 links per checkout and both 79-file publications. All 43 shared files matched across the four comparisons.

The [49 → 50 rehearsal](https://github.com/Heapy/reflekt/actions/runs/52747464542) at `4ba1bfb3` selected `c4541dc2`. Both JVM jobs and macOS with Kotlin 2.5.0 passed. Three attempts left Kotlin 2.4.21 without an Apple runner. Local macOS ARM64 verified that revision, 18 JVM samples, 11,443 links per checkout and two 79-file publications. All 43 shared files matched across both Kotlin versions and hosts.

The [50 → 51 rehearsal](https://github.com/Heapy/reflekt/actions/runs/52759064416) at `e2b773b7` selected `7b51187b`. Both JVM jobs and macOS with Kotlin 2.4.21 passed. After three Apple runner cancellations, local macOS ARM64 verified Kotlin 2.5.0 at the same commit, including 18 JVM samples, 11,465 links per checkout and two 79-file publications. The 43 shared files matched across all four combinations.

At `c01ffd46` both [hosted JVM jobs](https://github.com/Heapy/reflekt/actions/runs/52774673449) and local macOS ARM64 rehearsals passed the 50 → 51 upgrade from `7b51187b` and 18 JVM samples per configuration. Independent checkouts reproduced 43 JVM or 79 portable publication files and verified 11,465 links each. All 43 common files matched across all four configurations. Both hosted portable publication jobs were cancelled before runner assignment. The [deployed site](https://github.com/Heapy/reflekt/actions/runs/52774608717) matched the local build on 20 checks across the root and versioned paths, including both operation tables and the migration guide.

The first local 2.4.21 provider removal check detected Metaspace exhaustion despite a successful build. A fresh run passed. The [provider history](../integration/release/spi.py) now uses one isolated Gradle daemon per run for the initial, incremental and clean builds. Both versions reproduced byte-identical JARs after the last provider disappeared. [Release checks](../integration/release/test_process.py) fail on heap or Metaspace pressure even if Gradle exits successfully.

## CI targets

These are duration targets. Compare each job separately from queue time. Keep long campaigns off the pull request path and promote minimized regressions into the fast suite.

At [`2ac754f6`](https://github.com/Heapy/reflekt/actions/runs/52590809583) the build took 5m42s and incremental checks took 15m10s and 17m54s. The [PR workflow](../.github/workflows/gradle-build.yml) now runs provider histories alongside archive checks and pairs compiler payloads in parallel with consumers. All 21 jobs passed on each revision below. Times in each pair follow Kotlin 2.4.21 then 2.5.0.

| Revision | Build | Paired payloads | Incremental | Archives and providers |
|---|---:|---:|---:|---:|
| [`0abc54f8`](https://github.com/Heapy/reflekt/actions/runs/52613885792) | 3m55s | 3m34s | 7m29s / 9m46s | 8m11s / 7m31s |
| [`74a1aef3`](https://github.com/Heapy/reflekt/actions/runs/52618384449) | 2m40s | 2m55s | 7m12s / 8m20s | 9m24s / 8m13s |
| [`33c60d07`](https://github.com/Heapy/reflekt/actions/runs/52622373697) | 3m31s | 3m24s | 10m27s / 8m06s | 9m42s / 9m44s |
| [`6b0614a5`](https://github.com/Heapy/reflekt/actions/runs/52628612689) | 3m15s | 4m05s | 8m59s / 8m36s | 7m21s / 9m54s |
| [`42635edf`](https://github.com/Heapy/reflekt/actions/runs/52632278907) | 1m57s | 3m34s | 10m02s / 7m09s | 6m55s / 6m44s |
| [`257244d7`](https://github.com/Heapy/reflekt/actions/runs/52636246361) | 3m17s | 2m47s | 11m26s / 10m40s | 7m21s / 10m40s |
| [`bcc4b9ef`](https://github.com/Heapy/reflekt/actions/runs/52667208571) | 3m19s | 2m44s | 10m07s / 7m41s | 9m35s / 5m49s |
| [`afe847cc`](https://github.com/Heapy/reflekt/actions/runs/52678655630) | 3m57s | 3m37s | 8m46s / 9m52s | 7m04s / 6m27s |
| [`a0a6471b`](https://github.com/Heapy/reflekt/actions/runs/52685275793) | 3m48s | 2m58s | 7m15s / 11m18s | 6m31s / 10m46s |
| [`c6f06c2f`](https://github.com/Heapy/reflekt/actions/runs/52689270122) | 3m22s | 3m11s | 10m47s / 7m46s | 7m43s / 7m19s |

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
