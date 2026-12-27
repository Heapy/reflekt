# Reflekt Architecture 2.0

[Milestone](https://github.com/Heapy/reflekt/milestone/1) · [Baseline source](https://github.com/Heapy/reflekt/tree/b3aed5f) · [Single-host measurements](https://github.com/Heapy/reflekt/actions/runs/51991604938)

New reflection features are frozen during the migration. Keep the two compiler builds, the generated index and the runtime usable at each commit. The final acceptance test adds one operation through the same analysis path used for diagnostics, documentation and code generation.

## Acceptance audit

Run `./gradlew build publishAllPublicationsToFixtureRepository` before the consumer checks. Repeat each versioned command with `2.4.21` and `2.5.0`. Keep the milestone open until the performance comparison, independent review and control operation have evidence on the final candidate.

| Phase | Acceptance check | Evidence |
|---|---|---|
| 0 · Behavior | Reproduce the baseline and compare identical programs with Full and Lite | [Scenarios below](#behavioral-baseline), [public ABI](../core/api), [baseline measurements](#performance-gates) |
| 1 · Contract | Reject a stale format before dispatch. Isolate immutable tables from their builders. | [Provider format](../core/src/test/kotlin/io/heapy/reflekt/DirectoryTest.kt), [legacy service detection](../core/src/test/kotlin/io/heapy/reflekt/RegistryPublicationTest.kt), [immutable tables](../core/src/test/kotlin/io/heapy/reflekt/MetadataTest.kt), [compiler compatibility](../integration/incompatible-runtime) |
| 2 · Decisions | Check the registry against both compiler distributions and verify STRICT and REPORT use the same decisions | [Registry checker](../compiler/src/commonTest/kotlin/io/heapy/reflekt/plugin/linkage), [diagnostic cases](../integration/modes.sh), [generated reference](https://heapy.github.io/reflekt/operations.html) |
| 3 · Transformations | Preserve results, exceptions and evaluation order with each pass disabled. Recheck cross-file decisions after edits. | [Pass isolation](../integration/optimizations.sh), [incremental history](../integration/query-history.sh), [constructors](../integration/scenarios/DirectConstruction.kt) |
| 4 · Runtime | Exercise hand-built metadata, competing publication, access grants, bound calls, defaults and generic graphs | [Core tests](../core/src/test/kotlin/io/heapy/reflekt), [frozen dependency consumer](../integration/dependency-update.sh) |
| 5 · Adapters | Launch the minimum application without Full or Lite. Load Full and Lite independently in real consumers. | [Classpath checks](../integration/check.sh), [mixed Gradle projects](../integration/mixed.sh), [class loaders](../integration/app/src/test/kotlin/Loaders.kt) |
| 6 · Cost | Compare time, allocation and artifact size on one machine. Retain the original workload. | [Measurements and gaps](#measurement-record) |
| 7 · Enforcement | Validate dependencies, API, compiler signatures, complexity and consumer bytecode in CI | [K2 verification](../.github/workflows/gradle-build.yml), [structural rules](#enforcing-boundaries) |

## Module boundaries

| Artifact | Responsibility | Reflekt dependencies |
|---|---|---|
| `reflekt-core` | Immutable metadata, indexes, resolution, access, invocation and type relations | None |
| `reflekt-runtime` | Entry points for lowered `kotlin.reflect` calls | Core |
| `reflekt-fallback` | Optional JVM implementation for missing facts | Core |
| `reflekt-lite` | Lite interfaces and JVM mappings | Runtime |
| `reflekt-dsl` | Discovery and named construction | Runtime |
| `reflekt-compiler` | K2 analysis and generation, compiled through DevKit | Shared source contracts only |
| `reflekt-gradle-plugin` | Compiler selection, dependencies, directory linker and launcher | Shared build contracts only |

Follow the [migration guide](https://heapy.github.io/reflekt/migration.html) when changing compiler builds. The plugin checks the runtime format before lowering. At startup the registry checks contributors before dispatch. The bootstrap rejects old service files during linking, including files left inside JARs. The format and both descriptor paths live in [IndexFormat](../shared/io/heapy/reflekt/contract/IndexFormat.kt).

Libraries implement the newest supported `KCallable` interface at compile time. Their published stdlib requirement is the oldest supported version. Test the actual consumer classpath on both DevKit targets. In particular, Kotlin 2.4 lacks `KCallable.container`, so Lite resolves owners from indexed references.

## Enforcing boundaries

Run `./gradlew checkArchitecture` and `integration/architecture-cache.sh` to check compiled artifacts and replay the checks with the configuration cache. [ASM checks](../gradle/architecture) reject package cycles, accidental dependencies between adapters, writes to IR during analysis, independent decisions in diagnostics and argument binding outside core. Negative fixtures exercise the checks in memory. The IR analysis follows local aliases and collection views within one method. A call into an arbitrary helper still requires review. The suite also compares each compiler's optional passes with the disabled integration and performance controls.

When the index contract changes, review `build/reports/architecture/generated-index-abi.txt` against the previous build. It records provider types, wire constants, JVM descriptors, signatures and call targets in the bridge packages. Append the reported SHA-256 and a reason to [the compatibility history](../gradle/generated-index-abi.tsv). Use `compatible` for compatible additions at the current version. For an incompatible change, increase `IndexFormat.VERSION`, use `breaking` and document the rebuild in the migration guide. The checks verify the version and fingerprint. Reviewers must assess compatibility, including changes in meaning that preserve the descriptors.

Run `./gradlew checkArchitecture detekt checkKotlinAbi` for the structural checks included in `build`. The [dependency rules](../gradle/architecture.gradle.kts) check production project edges, resolved library classpaths and references in packaged bytecode. The compiler shares source contracts. Only DevKit tests use published adapters.

`checkRuntimeModules` resolves the application artifacts together on the Java module path to catch split packages. `checkCorePackages` checks the compiled package graph with `jdeps` against an ordered list of permitted edges. Allowed dependencies always point to earlier packages.

* Metadata builders publish immutable tables. Invocation and the platform SPI depend on the parameter model. They cannot open the registry.
* Selection holds only public references and positions that require fresh access grants. Resolution combines selected members with type relations and class-loader-specific fallback.
* The index owns each canonical callable cache. Readers probe by identity without locking. Cold writers grow a table without moving entries in an array visible to other threads. Bound references and equal copies never enter it.

See [the constraints](../gradle/architecture.gradle.kts) for the full edge list. After reviewing an intentional public signature change, run `./gradlew updateKotlinAbi` separately and commit the API diff. For the [portable catalog](../portable/catalog/api), run `./gradlew -p portable -Pcompiler=2.5.0 :catalog:updateKotlinAbi` and review the JVM and KLIB diffs together. Check both versions with `:catalog:checkKotlinAbi`.

[Detekt](../gradle/detekt.yml) limits branching in a handler (cyclomatic 15, cognitive 22) while allowing flat dispatch tables. Keep nested IR builders within five levels, methods within 75 lines and individual classes within 375 lines. Extract a decision or a stage when a limit is reached. Inspect `build/reports/detekt/results.sarif` for violations.

## Registry lifetime

Typed class operations and callable references use the declaring class loader. If its registry has no fallback provider, lookup continues in the context registry. A plugin can supply `reflekt-fallback` locally. The loader defining `kotlin-stdlib` must also see `kotlin-reflect` because the stdlib selects its reflection implementation once. In parent-first containers, put both Kotlin libraries in the shared parent.

Discovery by name or package uses the thread context loader when it descends from the runtime loader. Restore the original context after using a plugin. A closed application installs one fixed registry before its first lookup.

With [`ClassValue`](https://developer.android.com/reference/java/lang/ClassValue), a provider defined by a plugin loader keeps its discovery registry alive. A provider inherited from a parent cannot own the child registry. Without a local provider or `ClassValue`, discovery may repeat after garbage collection.

An unbound [parameter key](../core/src/main/kotlin/io/heapy/reflekt/model/ParameterMetadata.kt) identifies its declaration, position and accessor. A retained key still works after a weak registry reload. Identically named classes from separate loaders keep distinct keys. The [name table](../core/src/test/kotlin/io/heapy/reflekt/MemberLookupTest.kt) shares the registry's cycle detection. A failed initialization can retry. [Lite views](../lite/src/test/kotlin/io/heapy/reflekt/lite/LitePublicationTest.kt) allow concurrent initialization and publish one complete result without sharing access grants.

Reflekt uses weak keys and values for classes that can outlive its caches. The [loader fixture](../integration/app/src/test/kotlin/Loaders.kt) also simulates a JVM without `ClassValue`. With that API hidden, Full 2.4.21 and 2.5.0 can retain a plugin class even for plain `Class.kotlin` until the host unloads. Use the minimal runtime in long-lived hosts that require independent unloading on these systems. The fixture compares Reflekt against the same plain Kotlin operation and checks collection of the lookup, the miss path and the entire host.

## Adding an operation

`./gradlew :reflekt-compiler:checkOperationRegistry` reads Kotlin metadata from each supported stdlib and Full release, Lite, and the packaged Reflekt libraries. It checks declared reflection members, public declarations in the Kotlin and Lite root packages, their full and JVM extensions, and the `Reflekt` object in both directions. The table distinguishes the stdlib `cast`, `safeCast` and `javaType` from their higher-priority counterparts in Full. Reified `typeOf` has no receiver. The [linkage check](../compiler/src/commonTest/kotlin/io/heapy/reflekt/plugin/linkage) compares helper contracts before erasure, including nullable results, projections, bounds, receiver type variables, context parameters and suspend markers. Different declarations sharing an IR key fail the build. Ordinary object methods and function invocation on `K*` interfaces are outside this inventory. Package functions with the same names still require a decision. A `Platform` row records an unhandled operation. REPORT and STRICT use the resolution for that call site.

The published [operation table](https://heapy.github.io/reflekt/operations.html) links a TSV per compiler release. `integration/modes.sh 2.5.0` enables `plugin:io.heapy.reflekt:traceDecisions=true` on the REPORT probe. Each trace line contains its visitation ordinal, the registry key, the selected route and whether STRICT would reject it. [The validator](../integration/decision_trace.py) checks each module’s ordinals against the exact multiset of compilation summaries, even when parallel logs interleave. The Full and Lite fixtures compare every source position, signature, occurrence count and fallback risk with all passes disabled. This includes the name read in a fused lookup and the conversion in a folded Lite class literal. Source line order can differ from visitation order. An unrelated extension can appear as an unsupported key outside the registry.

1. Register the source signature and resolution rule in [recognition](../compiler/src/commonMain/kotlin/io/heapy/reflekt/plugin/recognition). Preserve the distinction between getters, setters, extension receivers, generic arity, varargs and suspend calls. Inherited methods use the overridden declaration.
2. Select an existing emission strategy when possible. A helper accepts the receiver once, followed by value arguments in Kotlin order. Put shared semantics in the runtime. Only adapter conversions belong in Lite.
3. Exercise the operation against the original implementation, including invalid input. Run `integration/modes.sh`. The [diagnostic check](../integration/mode_diagnostics.py) matches each risky decision to a REPORT location and operation, then compares every source position, operation and reason with STRICT.
4. Run `./gradlew build site`. The [capability table](https://heapy.github.io/reflekt/operations.html) is generated for the guide and the versioned snapshot. No separate list of supported symbols is maintained.

### Control change · KCallable.contextParameters

The operation reuses parameter filtering, indexed helper emission and the existing diagnostics rule. It moved one signature from the platform list to [Extensions](../compiler/src/commonMain/kotlin/io/heapy/reflekt/plugin/recognition/Extensions.kt) and added a [runtime adapter](../runtime/src/main/kotlin/io/heapy/reflekt/runtime/CallableAdapters.kt). Those three production files and the runtime ABI dump are the entire operation-specific change. The resolver, emitter, reporting code, capability generator and Lite adapter stayed unchanged.

[The registry probes](contributing.md#checking-coverage-by-operation) execute `contextParameters` on a function with a real named context. The tests link the same signature to a generated helper, the source diagnostic, the capability table and an incremental rebuild.

The prerequisite was larger. Format 22 stores a context slot separately from the instance, extension receiver and value slots. Unbound reflective handles need every context argument. Kotlin 2.5 callable references can capture those slots. Context properties can also exceed the arity of `KProperty2`. Fixes to lowering, binding and the property views were needed before the small registration change could work. An operation that introduces a new calling convention still crosses these boundaries.

Run [compare.sh](../integration/compare.sh), [lite.sh](../integration/lite.sh) and [modes.sh](../integration/modes.sh) with each supported compiler. They cover captured and inherited parameters, missing arguments, annotations, default dispatch, suspend methods, accessors, one receiver evaluation, emitted helpers and the diagnostic on an unknown receiver. [ContextHierarchy](../integration/scenarios/ContextHierarchy.kt) also records the exact Full default-method failures and verifies Reflekt's result and side effects separately.

## Invocation boundaries

Core binds positional and named arguments, including the raw continuation slot. The adapters reuse the same [invoker](../core/src/main/kotlin/io/heapy/reflekt/invocation/IndexedInvoker.kt). A call to a suspended function can throw before suspension or deliver a failure through its continuation. Only the synchronous target boundary wraps a failure in `InvocationTargetException`.

On Android, ART can execute a resolved DEX `new-instance` instruction again after its first call failed during class initialization. Format 28 emits a class literal and a guard before allocation, outside the target exception handler. On Dalvik and ART, `Class.forName` with that class's defining loader enforces initialization. Other VMs bypass the lookup. The [closed application](../integration/app/src/main/kotlin/Closed.kt) repeats the same indexed, literal and factory call sites, checks the original error and subsequent `NoClassDefFoundError`, and counts default arguments and constructor bodies.

A JVM constructor initializes its owner before evaluating defaults. [Generated arguments](../compiler/src/commonMain/kotlin/io/heapy/reflekt/plugin/generation/InvokerGenerator.kt) preserve this order even when a default catches an exception or captures a previous value. On a desktop JVM, only after an `Error` on this path does core check the initialization state using the same class and its defining loader. On Native Image the check uses `Lookup.ensureInitialized` on the loaded class. This avoids a dynamic name lookup for a type without reflection registration. A failed initialization escapes unchanged. Inspecting the exception stack or cause could invoke user code. The [differential tests](../integration/scenarios/TargetFailures.kt) cover both cases and repeated calls.

## Changes across modules

A Kotlin classpath snapshot omits private constructors. For a literal `createInstance` query, the [Gradle transform](../gradle-plugin/src/main/kotlin/io/heapy/reflekt/ConstructorAbiTransform.kt) tracks the number of hidden constructors with no required arguments. It inspects Kotlin metadata even when the only public JVM constructors are synthetic bridges for value classes. Changing a default flag can invalidate the query without changing a JVM descriptor. Changing a constructor body or an unrelated private property leaves the marker unchanged. The compiler checks the complete Kotlin constructor metadata for ambiguity.

For an indexed annotation, the declaring library supplies omitted arguments by name. Explicit arguments stay in the consumer. The [classpath tests](../integration/constructor-history.sh) compare frozen JAR replacement, rollback and recompilation. Rebuild consumers of unindexed libraries when constructor choices or annotation defaults change.

[Binary member tests](../integration/binary-members.sh) swap indexed parents in both directions. Their children read inherited methods and properties from the installed providers. A marker interface can gain members. If a replaceable interface lacks a provider, the optional Full adapter handles inherited queries, including queries on a descendant. STRICT reports the fallback risk when the compiler cannot verify the interface provider. Declared-only queries still use the child's own rows.

Without Full, rebuild consumers after changing the members of an unindexed interface. Rebuild them in either mode when a change requires different JVM default-method bridges. A frozen child can contain an explicit call to the original interface and a copy of the original method annotations. Even Full can then differ from a clean build.

For competing inherited declarations Reflekt targets the Full behavior of the installed Kotlin stdlib version. Full 2.4 merges modality into the first declaration. Full 2.5 favors concrete superclass methods over abstract interface methods and keeps interface order for properties. Align the stdlib and Full versions when comparing their results.

## Compiler pipeline

`FileAnalyzer` snapshots declarations before the first IR change. `ReflectionRecognizer` matches declaration signatures, including inherited callable members. `ReflectionResolver` selects the safe path. A specialization can replace that decision together with its emitted expression. `CoverageReport` consumes the resulting decision. `CompilerSymbols` owns the symbol cache for one invocation. Both supported K2 versions use the same source through Compiler Plugin DevKit.

Disable any subset when isolating a change. Rewriting, argument validation and required lowerings such as calling an unindexed Java constructor remain active.

```kotlin
import io.heapy.reflekt.Optimization

reflekt {
    disabledOptimizations.set(setOf(Optimization.MEMBER_LOOKUP_FUSION, Optimization.DIRECT_INVOCATION))
}
```

`integration/optimizations.sh 2.5.0 all` compares the unoptimized program with the original Full and Lite programs. The verification matrix also disables each pass separately. The [bytecode checks](../integration/benchmark_passes.py) distinguish literal invocations from fused lookup targets and inspect compact class, method and callable records in generated providers. Lookup fusion requires an exact single-statement predicate comparing its parameter’s name with a string literal. Computed receivers must be evaluated once before any call arguments.

## Behavioral baseline

| Surface | Scenario | Executable contract |
|---|---|---|
| Kotlin classes | Literal folding, dynamic flags, visibility, objects, companions, constructors, members, nested classes, sealed subclasses, type parameters and supertypes | [Static paths](../integration/app/src/main/kotlin/FastPath.kt), [dynamic paths](../integration/app/src/main/kotlin/Dynamic.kt) |
| Kotlin enums | Static selection and invocation, inherited methods and access restrictions in java.base. Full 2.4.21 throws when calling the entries getter. The probe must return the enum entries on both versions. | [Oracle and probe](../integration/scenarios/Contracts.kt), [version-specific assertion](../integration/compare.sh) |
| Class relations | Casts, subclass checks, generic substitution, projections, nullability and star bounds | [Differential cases](../integration/scenarios/Scenarios.kt), [generated cases](../integration/generate.py) |
| Callables | Arguments, defaults, varargs, property accessors, delegates, bound and inherited references, parameter metadata and suspend dispatch | [Dynamic paths](../integration/app/src/main/kotlin/Dynamic.kt), [Full reference](../integration/compare.sh) |
| Member lookup | Missing and overloaded names, inaccessible results, left-to-right evaluation, argument count and repeated lookup | [Contracts](../integration/scenarios/Contracts.kt), [access isolation](../integration/app/src/main/kotlin/Lookup.kt) |
| Annotations | Runtime retention, values, repeatable annotations and parameter annotations | [Scenarios](../integration/scenarios/Scenarios.kt) |
| Lite | Class and package conversion, JVM member mappings, primary constructors, access, suspend calls and exceptions | [Original and transformed Lite](../integration/lite.sh) |
| Discovery | Class, object, property, method and top-level function queries across modules | [Consumer](../integration/app/src/main/kotlin/Main.kt), [closed application](../integration/closed.sh) |
| Compiler | Diagnostics, rewrites disabled, unsupported operations, clean versus incremental packaging | [Matrix](../integration/check.sh), [modes](../integration/modes.sh) |
| Dependency changes | Add and remove a superclass interface and property without recompiling the installed application | [JAR substitution](../integration/dependency-update.sh) |
| Optional dependencies | An absent superclass and a function argument from the same optional library cannot hide neighboring declarations | [Isolated application](../integration/optional) |
| Portable | Explicit catalogs, type selection and literal specialization | [JVM and portable plugins together](../integration/mixed.sh), [Consumer](../portable/consumer), [bytecode](../portable/bytecode.sh) |

The public JVM surface is recorded by Kotlin ABI validation. Run `./gradlew checkKotlinAbi` to verify it. Review the diff produced by `./gradlew updateKotlinAbi` with each intentional change. Rebuild consumers of snapshot compiler contracts together.

## Performance gates

Use the [comparison workflow](contributing.md#updating-the-jvm-comparison). Keep all inputs, the Kotlin and JVM versions and hardware constant. Compare independent forks and fresh processes. Treat noisy differences as inconclusive. The targets are at most 5% regression for warm calls and cold start, no extra allocation, at most 200 KiB of minimal runtime, 50% smaller compressed full indexes and 30% less clean Kotlin overhead. Measure overhead against the matching build without the plugin. Track the application JAR and third-party libraries separately.

The [pre-migration run](https://github.com/Heapy/reflekt/actions/runs/51991604938) used JDK 17.0.21.1 on an AMD EPYC 9V74. A cached one-class call took 5.98 ns/op and allocated 16 B/op. With 32 classes the mean was 34.00 ns/op, within the fork-level uncertainty of Lite’s 35.47 ns/op. First use took 73.06 ms across 21 fresh JVMs (median). The runtime JAR was 198,642 bytes.

| 500 classes, one file each | Full | Reflekt | Reflekt, one indexed class |
|---|---:|---:|---:|
| Clean Kotlin compilation, median ms | 749 | 2,882 | 915 |
| One edited file, median ms | 130 | 190 | 176 |
| Compressed index, bytes | 0 | 2,332,016 | 5,137 |

Use the same full workload when measuring the index reduction. Narrowing the index changes the workload. For clean builds, calculate overhead H as median Reflekt time minus median Full time F within each Gradle daemon. In each of three independent daemon pairs, calculate H_after − 0.70 H_before. The upper endpoint of the paired 95% Student interval across the three values must be nonpositive. Eleven measurements within one JVM do not give eleven independent JVMs. The small sample has limited power and shares a host.

Reject a pair if the larger Full median exceeds 1.25 times the smaller one. Repeat the test after scaling H_after by F_before / F_after. A pass that depends on this choice is uncertain, or incomparable when Full has significant drift. Adjustment cannot turn a miss into a pass. Single-pair historical intervals describe only those processes and cannot certify a new build.

### Measurement record

These are intermediate revisions. Compare columns within a run. CPU model, JVM processes, workloads and warm-up differ between runs.

| Experiment | Observation | Decision |
|---|---|---|
| [First use with Full present](https://github.com/Heapy/reflekt/actions/runs/52082250462) | `13ea3610` → `8082e70f`. With 120 fresh JVM pairs per cell, first use fell from 121.44 to 96.68 ms on one class and 193.58 to 173.73 ms on 32 classes. All six intervals passed. Filesystem caches were warm. | Use the stdlib name for an ordinary top-level class when its JVM name agrees. Keep custom mirrors and mapped names on their own path. [Against the original architecture](https://github.com/Heapy/reflekt/actions/runs/52082262085) four cells passed. Reflekt alone and the Lite adapter on one class were inconclusive. |
| [Android and Native Image](https://github.com/Heapy/reflekt/actions/runs/52081137065) | At `13ea3610`, the closed application's DEX on Android API 26 and 36 was 149,736 B with 1,192 method IDs on Kotlin 2.4.21 and 149,740 B with 1,193 on 2.5.0. Both contained 281 class definitions. Both native executables were 13,568,256 B. | Track the actual shrunk application separately from the compressed library limit. All six executions exercised the application assertions, including repeated use after initializer failure. |
| [Retained metadata](https://github.com/Heapy/reflekt/actions/runs/52073915081) | `b3aed5fc` → `9f80eab8`. With 1,024 one-method classes, touching all of them reduced live heap from 14,796 to 10,085 KiB. Touching only one increased it from 125 to 156 KiB. Median subsequent lookup, construction and invocation fell from 1,282 to 915 µs per new class. | Report the fixed cost as well as dense use. These are JVM-wide live heap changes from paired histograms. First-class latency was inconclusive. |
| [Compiler memory](https://github.com/Heapy/reflekt/actions/runs/52076211831) | `b3aed5fc` → `776ecc1e`. Six pairs per compiler and 1,000 indexed files. On Kotlin 2.5.0 the daemon's live heap was 102.38 → 102.82 MiB after a clean build and 107.83 → 105.63 MiB after an edit. On 2.4.21 the edit took 104.37 → 102.53 MiB. | Peak RSS differences were inconclusive on both compilers. This measures Gradle and the in-process compiler together. Forced GC runs outside the timing experiment. |
| [Format 27, all budgets](https://github.com/Heapy/reflekt/actions/runs/52069508639) | `b3aed5fc` → `d9e42e30`. Full index 2,277.36 → 1,077.45 KiB. One daemon pair measured 2,251 → 1,137 ms clean overhead and 256 → 257 ms per edit. Of 108 budget cells, 84 passed, 20 were uncertain and four missed. | Investigate first use with Full and three fractional JMH GC increases. The corresponding caller probes stayed at 24, 32 and 0 B/op for default binding, Lite construction and Lite metadata. Both allocation records remain in the gate. |
| [Single-host comparison](https://github.com/Heapy/reflekt/actions/runs/52069523444) | `d9e42e30`, AMD EPYC 9V74. A cached call took 2.72 ± 0.04 ns with Reflekt, 27.03 ± 0.40 with Full, 27.39 ± 0.46 with Lite and 2.52 ± 0.03 through the Reflekt Lite adapter. First use took 79.96, 258.22, 158.05 and 91.53 ms respectively. | Use the [interactive results](https://heapy.github.io/reflekt/performance.html) for the other workloads. With 32 classes the Reflekt lookup and call took 55.71 ± 6.43 ns, compared with Full at 77.52 ± 2.66 and Lite at 101.53 ± 0.99. This compares implementations within a revision. |
| [Paired end-to-end repeat](https://github.com/Heapy/reflekt/actions/runs/52063209888) | `b3aed5fc` → `94b2c7b1`. Median clean Kotlin overhead 2,763 → 1,502 ms. Index 2,277.36 → 1,077.65 KiB. One-file edit 291 → 311 ms. First use 96.45 → 100.87 ms, 95% margin against +5% −1.82 to +0.73 ms. | The index passes. Accounting for Full variation makes clean overhead inconclusive (95% margin −651 to +12 ms). First use remains inconclusive. The 32-class lookup and call regressed from 47.00 to 63.66 ns. Even with stable allocation, the time target failed. |
| [Named defaults, second run](https://github.com/Heapy/reflekt/actions/runs/52067915150) | `94b2c7b1` → `c23ec017`. One-class calls 11.99 → 10.65 ns, 95% paired change −1.88 to −0.79. Lite adapter 12.82 → 13.10 ns, −2.84 to +3.38. | The standard path improved again. Lite on 32 classes improved from 19.16 to 17.25 ns. One-class Lite is inconclusive. |
| [Post-shrink application](https://github.com/Heapy/reflekt/actions/runs/52073924424) | `9f80eab8`. Kotlin 2.4.21 and 2.5.0 produced 153,932 and 154,000 bytes of DEX with 273 class definitions each. Both Native Image executables were 13,568,256 bytes. | Recheck DI, event delivery, defaults, suspension and RPC failures after shrinking. The earlier smaller fixture lacks these paths. |
| [Typed local getter](https://github.com/Heapy/reflekt/actions/runs/52063204178) | `b371dd43` → `94b2c7b1`. Reflekt 1.27 → 0.95 ns/op, 95% paired change −0.36 to −0.29. With Full on the classpath 1.27 → 0.96, −0.34 to −0.27. Both paths remain allocation-free. | Keep the specialization for an unambiguous getter in the declaring file. The compressed index grew by 956 bytes in the API workload. |
| [Default binding](https://github.com/Heapy/reflekt/actions/runs/52064116332) | `94b2c7b1` → `6500793b`. Reflekt 12.81 → 11.17 ns/op, 95% paired change −1.72 to −1.56. Lite adapter 13.07 → 13.26, −1.04 to +1.42. | In each Reflekt configuration, one of three candidate forks measured 40 B/op instead of 24. Repeat to distinguish an allocation regression from different JIT decisions. |
| [Matched hot paths](https://github.com/Heapy/reflekt/actions/runs/52064119053) | `b3aed5f` → `6500793b`. One-class lookup and invocation 13.70 → 9.69 ns/op. Property read 0.92 → 0.91. With 32 classes, lookup and invocation 63.77 → 58.92 (inconclusive), read 23.74 → 11.47. | Named defaults through Lite increased from 19.26 to 21.76 ns/op, 95% paired change +1.96 to +3.05, while allocation fell from 40 to 24 B/op. This fails the 5% time target in this run. |
| [Format 26, paired builds](https://github.com/Heapy/reflekt/actions/runs/52063207050) | `b3aed5f` → `94b2c7b1`. Median clean Kotlin overhead 2,788 → 1,331 ms, Full 1,193 → 1,219 ms. Edit 306 → 264 ms. Median clean wall time 5.32 → 3.72 s. Full index 2,277.36 → 1,077.65 KiB. | Meets clean overhead (−52.3%), full index (−52.7%) and runtime (199.63 KiB). The overhead interval lay 249–844 ms below the allowed value. These results include specializing local property reads. |
| [Linked application on format 26](https://github.com/Heapy/reflekt/actions/runs/52063213127) | The shrunk fixture ran on Android API 26 with 109,216 bytes of DEX. The Native Image build reported 13.37 MB total file size. | The fixture now also checks target and initialization failures on both execution paths. Compare sizes only with the same fixture. |
| [Repeat on EPYC 9V45](https://github.com/Heapy/reflekt/actions/runs/52054269226) | `b3aed5f` → `8f872ecd`. Full index 2,277 → 1,076 KiB. Median clean overhead 1,561 → 827 ms, edit 186 → 206 ms. First use 59.92 → 61.92 ms for one class, 140.84 → 117.96 ms for 32. | The clean overhead interval crossed the target. For 32 classes, lookup and invocation regressed from 20.44 to 44.51 ns/op at 56 B/op on the caller. Lite adapter default calls rose from 10.44 to 12.89 ns/op. These paths require repeat runs and JIT analysis. |
| [Lite constructor publication](https://github.com/Heapy/reflekt/actions/runs/52057589697) | `f7d13cfa` → `fd3fd64b`. Lite adapter lookup and construction 7.00 → 5.62 ns/op, 95% paired change −1.88 to −0.89 ns. Cached construction 4.22 → 4.17 ns/op, interval −0.43 to +0.33 ns. Both use 32 B/op. | Publish the winning list of public constructors and release the initializer. The benefit is in lookup. |
| [Frozen declaration arity](https://github.com/Heapy/reflekt/actions/runs/52057950423) | `fd3fd64b` → `df979be6`. Cached invocation 2.14 → 1.96 ns/op in Reflekt, 2.06 → 1.81 with Lite, 2.14 → 1.91 with Full on the classpath. All used 16 B/op. | Only the latter two paired intervals exclude zero. The arity replaces the precomputed visibility field. GeneratedFunction stayed at 56 bytes with compressed references on the measured JDK 17. |
| [Extended matrix](https://github.com/Heapy/reflekt/actions/runs/52045359675) | At `04c30c1f`, suspend calls took 89.28 ± 2.47 ns/op and 160 B/op in Reflekt, 93.17 ± 3.60 and 184 with the Lite adapter, 106.65 ± 1.46 and 328 in Full, 592.12 ± 20.73 and 984 in Lite. | Keep thread counts separate. For two arguments and 1,024 receivers, Reflekt vs Full measured 318 ± 3 vs 451 ± 16 ns/op with one thread and 1,444 ± 23 vs 1,226 ± 22 with 16 threads on four CPUs. |
| [Paired end-to-end run](https://github.com/Heapy/reflekt/actions/runs/52048372080) | `b3aed5f` → `00c45b55`. Overhead 2,155 → 1,146 ms, Full 853 → 899 ms. Edit 212 → 269 ms. First use 71.96 → 73.39 ms on one class and 175.63 → 145.73 ms on 32 classes. | Cold Reflekt calls, clean overhead and full index met the budgets. Warm property reads regressed from 0.81 to 1.07 ns and Lite constructor lookup from 4.86 to 6.36 ns. The edit result varies across runs. |
| [Named binding](https://github.com/Heapy/reflekt/actions/runs/52050626127) | `41a30800` → `213b276f`. On one class, JMH measured 40 → 24 B/op for a default call in both adapters. Reflekt time 14.77 → 15.23 ns/op, paired change −1.83 to +2.76 ns. | Keep the binder split for allocations. There is no clear latency improvement. With 32 classes both adapters still allocate 40 B/op. |
| [Unindexed JDK class](https://github.com/Heapy/reflekt/actions/runs/52053718269) | `8cce7e5b` → `8f872ecd`. At 16 threads, Reflekt with Full 2,532 → 167 ns/op and Reflekt with Lite 3,278 → 465 ns/op. Direct Full and Lite controls took 48 and 33 ns/op respectively on the candidate. | Avoid serializing a miss. The indexed lookup still adds cost when every request reaches a provider outside Reflekt. No clear change for a Kotlin class with a cacheable miss. |
| [Comparison controls](https://github.com/Heapy/reflekt/actions/runs/52050632578) | At `213b276f` the same direct 32-class call measured 2.52 to 11.66 ns/op across classpaths. The largest 95% fork interval was ±19.73 ns/op. | Withhold 32-class ratios. [Interleave](../integration/benchmark.py) engines for each operation and reconstruct results from individual forks. |
| [500 files, paired builds](https://github.com/Heapy/reflekt/actions/runs/52020582177) | `b3aed5f` → `fef68c3`. Median clean overhead 2,008 → 934 ms. Full control 974 → 995 ms. Compressed full index 2,277.36 → 1,100.61 KiB. Edit 245 → 233 ms. | Meets the clean build and full index targets on this pair. Repeat after changing the format. |
| [Format 22, paired builds](https://github.com/Heapy/reflekt/actions/runs/52042956945) | `b3aed5f` → `90650e8`. Clean overhead 2,316 → 1,089 ms, Full 925 → 925 ms. Edit 245 → 225 ms. Compressed full index 2,277.36 → 1,075.79 KiB. Core plus runtime 199.66 KiB. | The clean overhead fell 53.0%. The 95% interval was 233 to 609 ms below the allowed overhead. The index shrank 52.8%. |
| [Linked application](https://github.com/Heapy/reflekt/actions/runs/52043661964) | At `caa54e8`, the application with context arguments and defaults ran as a GraalVM native image and as a 97,388-byte R8 DEX on Android API 26. | Count the entire shrunk fixture, including its application code. This measurement is independent of the two-JAR limit. |
| [Pass isolation](https://github.com/Heapy/reflekt/actions/runs/52019870972) | Single-member fusion 13.31 vs 55.64 ns/op disabled. Shared handles 3.47 vs 43.44 ns/op for calls and 1.30 vs 0.96 ns/op for reads. Specializing a literal property cost 24 additional B/op. | Keep call fusion. Track property reads and allocation separately. |
| [10,000 files](https://github.com/Heapy/reflekt/actions/runs/52011620134) | Full, complete index, one indexed class. Clean builds 9.33 / 29.85 / 9.52 s, edits 404 / 459 / 398 ms, first use 207 / 103 / 73 ms. | Scope `indexIncludes` to the required declarations when the application knows the discovery boundary. |
| [10,000 files, format 22](https://github.com/Heapy/reflekt/actions/runs/52045368395) | Full, complete index, one indexed class. Clean builds 13.75 / 39.12 / 14.35 s, edits 436 / 618 / 486 ms, first use 291.8 / 125.3 / 87.7 ms. App JAR 7,033 / 30,278 / 7,037 KiB. | The complete index trades build time and artifact size for earlier first use. These are medians from a separate runner, so compare only within this row. |
| [Two arguments, 1,024 receivers](https://github.com/Heapy/reflekt/actions/runs/52027909369) | One thread. Reflekt 946 ± 71 ns/op, Full 581 ± 72, Lite 557 ± 116, Reflekt with Lite 447 ± 45. | Investigate collisions on unshared handles. Preserve the many-receiver case. |
| [Probe collisions, paired](https://github.com/Heapy/reflekt/actions/runs/52034682841) | 1,024 receivers, one thread. Reflekt 885.37 → 438.51 ns/op (95% paired change −507.31 to −386.40 ns), 79.71 → 64 B/op. Full 651.18 and Lite 677.09 ns/op on the candidate. At one receiver the Reflekt interval includes zero. | Keep identity checks and open addressing. The table holds canonical unbound declarations only. |
| [Member lookup and default calls](https://github.com/Heapy/reflekt/actions/runs/52045303027) | `90650e8` → `04c30c1`. Reflekt lookup and call on 32 classes 89.18 → 66.60 ns/op (95% paired change −27.46 to −17.70 ns). On one class 15.39 → 12.87 ns/op. The one-class default call rose from 20.86 to 22.09 ns/op (95% change +0.64 to +1.82 ns), 40 B/op on both. | Track default binding separately from lookup. The Lite adapter default call fell from 28.30 to 23.38 ns/op on this pair. |
| [Pass isolation after allocation fixes](https://github.com/Heapy/reflekt/actions/runs/52040556314) | Literal property 0.51 ± 0.01 vs 10.42 ± 0.05 ns/op disabled, both 0 B/op. Constructor 32 B/op. Shared references cut the 500-file index from 2,209.9 to 1,075.8 KiB. Reads 1.07 vs 0.81 ns/op. | The singleton-list change removed the 24 B/op temporary allocation. Keep auditing reads and default calls, which still measured 40 B/op. |
| [Generic return type](https://github.com/Heapy/reflekt/actions/runs/52031863986) | Reflekt 41.39 → 41.72 ns/op, paired change +0.13 to +0.53 ns at 95%. Full 3.14 ns/op. Reflekt with Lite allocated 104 B/op. | Resolving the bound receiver once fixes repeated evaluation. The smaller lookup method alone did not improve throughput. |

The [paired Lite adapter run](https://github.com/Heapy/reflekt/actions/runs/52033957609) measured a drop from 43.59 to 4.38 ns/op and 104 to 0 B/op for generic return types. Ordinary Reflekt still took 42.08 ns/op against Full’s 3.17 on that revision.

[Sharing eligible generic references](https://github.com/Heapy/reflekt/actions/runs/52034994646) reduced the same operation from 39.28 to 6.52 ns/op in Reflekt (95% paired change −32.91 to −32.62 ns). Reflekt with Lite improved from 37.29 to 5.95 ns/op, saving 104 B/op. Both adapters measured 0 B/op. The unchanged Full and Lite controls measured 4.29 and 497.80 ns/op respectively on the candidate.

Caching a second reader in each consumer field shortened the AArch64 C2 path from 36 to 30 instructions for one final receiver. It also added 124–280 compressed bytes per consumer and grew an eight-property object from 48 to 80 bytes on JDK 17. The general `KProperty1` path grew from 29 to 31 instructions. We discarded that prototype. Instruction counts alone cannot establish a latency win.

`./gradlew checkMinimalRuntime` sums both compressed JARs, including metadata and service descriptors, and fails above 204,800 bytes. The full-index requirement includes every generated provider, directory, invoker and service descriptor. Use the paired workflow's unchanged Full and Lite controls to distinguish a product regression from runner drift. Never count an inconclusive interval as a pass.
