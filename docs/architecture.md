# Reflekt Architecture 2.0

[Milestone](https://github.com/Heapy/reflekt/milestone/1) · [Baseline source](https://github.com/Heapy/reflekt/tree/b3aed5f) · [Single-host measurements](https://github.com/Heapy/reflekt/actions/runs/51991604938)

New reflection features are frozen during the migration. Keep the two compiler builds, the generated index and the runtime usable at each commit. The final acceptance test adds one operation through the same analysis path used for diagnostics, documentation and code generation.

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

Apply `io.heapy.reflekt` to each indexed JVM module and rebuild all contributors together after a format change. The plugin supplies the standard adapter and makes Full extensions available at compile time. Enable `dsl.set(true)`, `lite.set(true)` or `fallback.set(true)` independently inside `reflekt { }` at the point of use. Remove manual exclusions and direct dependencies on the former `runtime` artifact. The Gradle plugin IDs and Kotlin imports stay the same.

Libraries implement the newest supported `KCallable` interface at compile time. Their published stdlib requirement is the oldest supported version. Test the actual consumer classpath on both DevKit targets. In particular, Kotlin 2.4 lacks `KCallable.container`, so Lite resolves owners from indexed references.

## Enforcing boundaries

Run `./gradlew checkArchitecture detekt checkKotlinAbi` for the structural checks included in `build`. The [dependency rules](../gradle/architecture.gradle.kts) check production project edges, resolved library classpaths and references in packaged bytecode. The compiler shares source contracts. Only DevKit tests use published adapters. After reviewing an intentional public signature change, run `./gradlew updateKotlinAbi` separately and commit the API diff.

[Detekt](../gradle/detekt.yml) limits branching in a handler (cyclomatic 15, cognitive 22) while allowing flat dispatch tables. Keep nested IR builders within five levels, methods within 75 lines and individual classes within 375 lines. Extract a decision or a stage when a limit is reached. Inspect `build/reports/detekt/results.sarif` for violations.

## Registry lifetime

Typed class operations and callable references use the declaring class loader. If its registry has no fallback provider, lookup continues in the context registry. A plugin can supply `reflekt-fallback` locally. The loader defining `kotlin-stdlib` must also see `kotlin-reflect` because the stdlib selects its reflection implementation once. In parent-first containers, put both Kotlin libraries in the shared parent.

Discovery by name or package uses the thread context loader when it descends from the runtime loader. Restore the original context after using a plugin. A closed application installs one fixed registry before its first lookup.

[`ClassValue`](https://developer.android.com/reference/java/lang/ClassValue) stores metadata on classes defined by the cache's loader or its descendants. On other classes and systems without this API, weak keys and weak values prevent a longer-lived class from retaining an unloaded application. The [container fixture](../integration/app/src/test/kotlin/Loaders.kt) verifies discovery, access to host declarations, fallback selection and collection of isolated loaders.

## Adding an operation

`./gradlew :reflekt-compiler:checkOperationRegistry` reads Kotlin metadata from each supported stdlib and Full release, Lite, and the packaged Reflekt libraries. It checks declared reflection members, the full and JVM extensions, and the `Reflekt` object against the registry in both directions. It also checks helper parameters, results, type argument counts and suspend markers. Ordinary object methods and function invocation are outside this inventory. A `Platform` row records an unhandled operation. REPORT and STRICT use the resolution for that call site.

1. Register the source signature and resolution rule in [recognition](../compiler/src/commonMain/kotlin/io/heapy/reflekt/plugin/recognition). Preserve the distinction between getters, setters, extension receivers, generic arity, varargs and suspend calls. Inherited methods use the overridden declaration.
2. Select an existing emission strategy when possible. A helper accepts the receiver once, followed by value arguments in Kotlin order. Put shared semantics in the runtime. Only adapter conversions belong in Lite.
3. Exercise the operation against the original implementation, including invalid input. Check REPORT and STRICT with `integration/modes.sh`. Both consume the same resolution as code generation.
4. Run `./gradlew build site`. The [capability table](https://heapy.github.io/reflekt/operations.html) is generated for the guide and the versioned snapshot. No separate list of supported symbols is maintained.

## Compiler pipeline

`FileAnalyzer` snapshots declarations before the first IR change. `ReflectionRecognizer` matches declaration signatures, including inherited callable members. `ReflectionResolver` selects the safe path. A specialization can replace that decision together with its emitted expression. `CoverageReport` consumes the resulting decision. `CompilerSymbols` owns the symbol cache for one invocation. Both supported K2 versions use the same source through Compiler Plugin DevKit.

Disable any subset when isolating a change. Rewriting, argument validation and required lowerings such as calling an unindexed Java constructor remain active.

```kotlin
import io.heapy.reflekt.Optimization

reflekt {
    disabledOptimizations.set(setOf(Optimization.MEMBER_LOOKUP_FUSION, Optimization.DIRECT_INVOCATION))
}
```

`integration/optimizations.sh 2.5.0 all` compares the unoptimized program with the original Full and Lite programs. The verification matrix also disables each pass separately. Lookup fusion requires an exact single-statement predicate comparing its parameter’s name with a string literal. Computed receivers must be evaluated once before any call arguments.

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

Use the same full workload when measuring the index reduction. Narrowing the index changes the workload. For the build target compare the change in clean Kotlin time minus the control on each revision.
