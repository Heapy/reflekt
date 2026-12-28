# Reflekt product roadmap

Reflekt aims to let Kotlin developers discover declarations, inspect metadata and invoke code across platforms using familiar Kotlin APIs. A library author should be able to build a router, service registry or schema generator without writing a compiler plugin for each one.

This proposal follows [Architecture 2.0](architecture.md) and [Quality & Reliability](quality-and-reliability.md). The [guide](https://heapy.github.io/reflekt/) and [generated operation table](https://heapy.github.io/reflekt/operations.html) describe shipped behavior. Code below illustrates proposed APIs. Milestones describe scope and acceptance criteria without committing to release dates.

## Investment priorities

| Priority | User outcome | First demonstration |
|---|---|---|
| 1 | Discover classes in ordinary Kotlin and Java dependencies | Find two payment providers in unchanged third-party JARs |
| 2 | Discover platform implementations from shared Kotlin code | Resolve analytics providers from `commonMain` without listing classes |
| 3 | Resolve static queries and validate registrations during the build | Reject duplicate HTTP routes with both source locations |
| 4 | Expose information available during compilation | Generate a configuration schema with defaults and documentation |
| 5 | Pay only for metadata and invocation paths in use | Compare a constructor-only application with a full index |

The table ranks product opportunities. The next engineering milestone after [Quality & Reliability](quality-and-reliability.md) is [Zero-overhead Reflection](#zero-overhead-reflection). Start with existing operations and workloads. Reuse its measurements and generation strategies as discovery, indexing and platform support expand.

## Evidence from users

The original project's issues describe concrete use cases. An open upstream issue does not establish that the fork still lacks the entire capability. The remaining work is listed below. The priorities above are a product judgment, not a ranking by request volume.

| Request | Remaining opportunity |
|---|---|
| [Java discovery #90](https://github.com/JetBrains-Research/reflekt/issues/90), [dependency selection #104](https://github.com/JetBrains-Research/reflekt/issues/104) | Index selected Java sources and dependency artifacts without requiring the plugin in their producers |
| [Generic function discovery #142](https://github.com/JetBrains-Research/reflekt/issues/142), [function information #140](https://github.com/JetBrains-Research/reflekt/issues/140) | Query top-level functions by annotation without knowing a function signature, then inspect the matches |
| [Cached queries #136](https://github.com/JetBrains-Research/reflekt/issues/136), [SmartReflekt across libraries #68](https://github.com/JetBrains-Research/reflekt/issues/68) | Precompute eligible queries across modules and invalidate results when contributors change |
| [IDE inspections #87](https://github.com/JetBrains-Research/reflekt/issues/87), [Maven #98](https://github.com/JetBrains-Research/reflekt/issues/98) | Explain what runs at compile time and support consumers outside Gradle |
| [Annotated classes in Kotlin Multiplatform](https://slack-chats.kotlinlang.org/t/16009621/if-i-d-like-to-retrieve-all-the-classes-marked-with-a-specif) | Automatically collect implementations on targets without JVM classpath scanning |
| [Default parameter values](https://discuss.kotlinlang.org/t/retrieve-default-parameter-value-via-reflection/7314) | Distinguish inspectable constants from expressions that run when a function is called |

Keep [incremental builds #69](https://github.com/JetBrains-Research/reflekt/issues/69) and [Kotlin version support #144](https://github.com/JetBrains-Research/reflekt/issues/144) as regression checks throughout the roadmap.

## Zero-overhead Reflection

**Goal** — bring eligible reflection calls close to direct Kotlin calls while preserving observable behavior. Keep the general invocation path for dynamic inputs. The targets below are research goals for this milestone. Existing [Architecture 2.0 performance gates](architecture.md#performance-gates) remain in force.

### Invocation

- [ ] **Typed invokers** — resolve a method, constructor or accessor once and reuse a signature-checked handle without packing arguments into a vararg array.
- [ ] **Primitive specialization** — measure primitive arguments and returns before adding public interfaces. Inspect descriptors and boxing at both ends of the call.
- [ ] **Named arguments** — specialize `callBy` when parameter keys are known and map construction can be eliminated safely. Preserve explicit nulls, argument evaluation order and errors.
- [ ] **Default arguments** — emit direct calls for known omissions. Test dependent defaults, side effects, inherited defaults and mask boundaries at 31/32/33 and 63/64/65 parameters.
- [ ] **Bound references** — avoid temporary wrappers when the handle cannot escape. Evaluate the receiver once and preserve access isolation and receiver lifetime.
- [ ] **Suspend calls** — reduce adapter and continuation allocations. Compare immediate completion, real suspension, cancellation and exceptional resumption.
- [ ] **Property access** — emit direct getter and setter calls where resolvable. Preserve virtual dispatch, custom accessors and delegated property semantics.
- [ ] **Megamorphic dispatch** — measure lookup and cached invocation separately across 1, 32, 256 and 1,024 receiver classes on 1, 4 and 16 threads. Exercise cache collisions and loader isolation.
- [ ] **Escape analysis** — compare generated code with JIT inlining and allocation profiles. Check whether temporary objects survive when the same call site sees many receiver classes.

### Discovery and metadata

- [ ] **Static queries** — precompute eligible [DSL selections](#3-compile-time-discovery-and-validation). Verify that the consumer performs no catalog scan or runtime predicate evaluation for fully resolved queries.
- [ ] **Query fusion** — eliminate intermediate collections in eligible lookup and invocation chains. Preserve ordering, exceptions and predicate side effects.
- [ ] **Demand-driven metadata** — explain which call or discovery root retains each metadata group. Compare a constructor-only consumer with a dynamic member query that must retain the full member set.
- [ ] **Closed-world specialization** — resolve eligible lookups at link time when the complete application graph is available. Recheck results after replacing a contributing dependency.
- [ ] **Metadata deduplication** — share immutable type and signature data without conflating declarations, loader identities or access grants.
- [ ] **Lazy initialization** — measure the first lookup in a fresh JVM. Verify that unrelated providers and application singletons remain uninitialized.

| Proposed strategy | Selection rule |
|---|---|
| `FULL` | Index every eligible declaration in scope |
| `EXPLICIT` | Use producer-selected roots and packages, building on `indexIncludes` |
| `DEMAND_DRIVEN` | Retain the facts required by known operations and any facts that can escape |
| `CLOSED_WORLD` | Specialize against the complete application graph at link time |

### Proposed performance budgets

| Metric | Target | Control |
|---|---:|---|
| Warm typed invocation latency | ≤ 1.2× | Direct Kotlin call with identical arguments and result consumption |
| Additional typed invocation allocation | 0 B/op | Same direct call |
| Additional allocation for a statically resolved property access | 0 B/op | Direct getter or setter |
| Additional allocation for a statically resolved `callBy` | 0 B/op | Direct call with the same omitted arguments |
| Runtime filters in a fully static query | 0 | Consumer bytecode and execution trace |
| Cached invocation across 1,024 receiver classes | Faster than both Full and Lite | Same receiver order, thread count and arguments |
| Minimal JVM runtime | ≤ 150 KiB | Sum of compressed core and runtime JARs |
| Compressed full index | ≥ 65% smaller | Pre-migration full index, 500 files |
| Clean Kotlin compilation overhead | ≥ 65% lower | Pre-migration overhead, 500 files |

Use [the pre-migration revision](https://github.com/Heapy/reflekt/tree/b3aed5f) for both reduction targets. Rebuild both revisions on the same host and JVM. Subtract the matching unindexed Full compile time from each indexed compile time. Keep all 500 providers in both full indexes. Report narrow indexes separately.

**Acceptance** — compare each candidate with its disabled control and run the same differential tests on both paths. Publish raw measurements, fork-level uncertainty, allocations, startup, clean and incremental build costs, JAR and DEX sizes. Report met, missed and inconclusive targets separately. Retain an optimization only with reproducible benefit and unchanged semantics. Record the evidence and trade-offs for rejected experiments.

## 1. Reflection completeness

**Goal** — let existing Kotlin code use standard reflection interfaces with predictable behavior when Full or Lite is absent.

- [ ] Use the [operation registry](../compiler/src/commonMain/kotlin/io/heapy/reflekt/plugin/recognition) to identify remaining gaps per Kotlin version and receiver type. Carry forward the `contextParameters` acceptance case from Architecture 2.0.
- [ ] Cover abstract receiver interfaces, property accessors, delegates, companion extensions, nullability transformations, default types and JVM erasure.
- [ ] Exercise private and internal top-level declarations, nested generic outer receivers, reified calls with known type arguments and incomplete member sets.
- [ ] Specify bidirectional Java mappings and lambda introspection. Return actual JVM objects where required. Document cases that require platform reflection or cannot be resolved from available metadata.
- [ ] Make generic and suspend top-level declarations searchable by annotation without supplying a function signature. Return inspectable handles even when invocation needs additional type information.

**Acceptance** — each newly supported signature has differential and negative tests, a coverage decision, a bytecode check and an automatically generated capability row. Test applicable Lite operations against Lite. Include a consumer that passes handles through base interfaces and a precompiled library whose internal calls cannot be rewritten.

## 2. Universal indexing

**Goal** — search selected dependencies without rebuilding or modifying their JARs.

```kotlin
reflekt {
    dependencies {
        include("com.example:domain")
        include("org.example:plugins")
        includePackage("com.example.models")
    }
}

val providers = Reflekt.classes()
    .withSuperType<PaymentProvider>()
    .toList()
```

- [ ] Start with public Kotlin and Java declarations in explicitly selected JVM artifacts. Include locally compiled Java sources in mixed modules.
- [ ] Use a Gradle artifact transform to read Kotlin metadata and JVM class files, then produce companion indexes and legal invokers. Keep the original artifacts intact.
- [ ] Key cached output by artifact contents, target JVM, selection, generator configuration and index format. Deduplicate artifacts that already ship compatible providers.
- [ ] Define behavior for multi-release JARs, optional types, duplicate classes, inaccessible members and unsupported metadata versions. Explain omitted declarations in REPORT.

**Acceptance** — an application finds and invokes one Kotlin and one Java provider without Full or Lite. A second build reuses cached output. Replacing, removing and restoring either dependency gives the same results as a clean build. A package excluded by the consumer contributes no declarations.

## 3. Compile-time discovery and validation

**Goal** — resolve queries whose inputs are known and catch invalid registrations before the application starts.

```kotlin
val handlers = Reflekt.methods()
    .withAnnotation<Route>()
    .suspending()
    .withParameter<Request>()
    .returningSubtypeOf<Response>()
    .requireUniqueByAnnotationArgument("path")

val backend = Reflekt.objects()
    .withSuperType<Database>()
    .requireSingle()
```

- [ ] Extend existing exact signature filters with generic assignability, receiver types, annotation values, transitive meta-annotations, exclusions and Boolean composition.
- [ ] Support recursive package, module and source-set scopes. Add visibility, concrete class, property mutability, nullability and backing-field predicates.
- [ ] Precompute static selections into references or invokers. Retain dynamic predicates at runtime with the original order, side effects and exception behavior. Cache only results independent of mutable state and user receivers.
- [ ] Validate cardinality, constructor availability, signature constraints and unique annotation keys. Check cycles only for explicitly declared dependency graphs.
- [ ] Perform global validation when the final application graph is known. A library with unknown downstream contributors must defer the check or explain why completeness cannot be proven.

**Acceptance** — a closed application with two identical routes fails with both declaration locations. Removing one route restores the build. An eligible static lookup emits no catalog scan. A mixed query evaluates its dynamic predicate exactly as often as the original program.

### First application — service discovery

Generate a lazy, deterministic registry behind `Reflekt.services<StorageProvider>()`. Define duplicate and priority rules, validate factories and optionally emit JVM `META-INF/services` entries. Test multiple contributing modules and verify that listing providers does not instantiate them.

## 4. Extended metadata

**Goal** — make source-level information available to schema, documentation and tooling authors through opt-in metadata.

```kotlin
data class Config(
    val port: Int = 8080,
    val host: String = "localhost",
    val id: UUID = UUID.randomUUID(),
)

sealed interface DefaultValue {
    data object Absent : DefaultValue
    data class Constant(val value: Any?) : DefaultValue
    data object Computed : DefaultValue
    data object Unknown : DefaultValue
}
```

| Metadata | Contract |
|---|---|
| Parameter defaults | Distinguish an explicit null constant, no default, a computed expression and unavailable information. Never execute user code during inspection |
| SOURCE and BINARY annotations | Capture source-only facts while compiling the producer. Read retained binary facts where available. Keep standard runtime annotation semantics intact |
| KDoc and locations | Opt in per producer. Use module-relative paths and allow stripping documentation and locations from production artifacts |
| Declaration facts | Expose top-level, override, tailrec, expect/actual, delegated property, custom accessor, backing field, crossinline, noinline and value-class information where known |
| Type aliases | Preserve source spelling alongside the expanded type when available. Preserve Kotlin type equality |

**Acceptance** — generate a configuration schema with port 8080 and a computed ID marker without calling the UUID factory. Repeat with an external JAR missing source metadata and report unavailable facts explicitly. Verify that disabled metadata leaves no documentation strings or local source paths in the artifact.

## 5. Multiplatform reflection

**Goal** — discover platform-specific implementations from shared code without maintaining explicit class lists.

```kotlin
// commonMain
interface AnalyticsProvider {
    fun track(event: Event)
}

val providers = Reflekt.objects()
    .withSuperType<AnalyticsProvider>()
    .toList()
```

- [ ] Extend [portable catalogs](../portable) with automatic collection across source sets and library boundaries. Keep explicit roots available for small applications.
- [ ] Resolve `expect` and `actual` declarations once per target. Include only contributors available to the selected compilation.
- [ ] Progress from class discovery, annotations and factories to properties, functions, suspend invokers and generic metadata. Publish a capability matrix per target.
- [ ] Keep common code independent of JVM class loading. Exercise final linked artifacts under dead-code elimination and shrinking.

**Acceptance** — the same consumer discovers shared and target-specific providers on JVM, Android, JS, Wasm and supported Native targets. A test adds a provider in a dependency without editing the consumer. Each target sees exactly its expected set and invokes a handler successfully.

## 6. Developer experience

**Goal** — make every transformation and runtime dependency explainable at its use site.

- [ ] Expose machine-readable resolution decisions with source locations, matching declarations, fallback reasons and metadata retention paths.
- [ ] Build IntelliJ IDEA inspections for constants, direct calls, indexed lookups and platform fallback. Offer navigation, query previews and fixes for missing index contributors.
- [ ] Provide Maven and command-line examples that reuse compiler selection, index generation and linking contracts. Document differences in incremental support.

**Acceptance** — an IDE fixture and command-line REPORT agree on the same call sites. A developer can trace an unexpected fallback to a dependency and see which declaration retains a metadata group. A Maven consumer runs from a clean checkout without Gradle.

## 7. Reflection SDK and ecosystem

**Goal** — let library authors describe discovery and validation using a stable API independent of Kotlin compiler internals.

- [ ] Expose a declarative subset for selecting declarations, projecting metadata, validating results and obtaining invokers. Diagnose unsupported expressions without executing arbitrary application code in the compiler.
- [ ] Prototype a router that projects annotated methods into route definitions. Reuse the same API for a schema generator as an independent consumer.
- [ ] Prototype data-class schemas, typed copy, map conversion, diff and patch. Test explicit nulls, omitted values, constructor-only properties and inaccessible constructors.
- [ ] Evaluate DI, configuration, event delivery, OpenAPI, GraphQL, CLI, RPC and MCP tool registration as external examples. Extract optional libraries only when examples demonstrate a reusable contract.

**Acceptance** — two independent libraries use published Reflekt APIs to generate working applications without importing compiler classes or shipping their own processors. Adding either library leaves the minimal runtime dependency graph unchanged for other consumers.

## Before the first public release

- [ ] Reset [`IndexFormat.VERSION`](../shared/io/heapy/reflekt/contract/IndexFormat.kt) to **0** once, after freezing the release ABI. Record format 0 as the first public [ABI baseline](../gradle/generated-index-abi.tsv) and preserve the snapshot history separately. Document the required rebuild of all indexed modules. Resume monotonically increasing versions for incompatible changes after release.
- [ ] Verify that the compiler, linker and runtime accept format 0 and reject missing versions and incompatible snapshot indexes, including when a future public version reuses a snapshot number.

## Completion rules

For each milestone, ship one runnable consumer, document unsupported cases and attach repeatable evidence for the acceptance checks. Use the [verification guide](contributing.md) and the [quality plan](quality-and-reliability.md) for shared test requirements. Update the generated capability inventory whenever standard API coverage changes. Keep proposals separate from the user guide until the corresponding examples compile and run.
