# Reflekt delivery plan

**End goal** — a JVM application adds one Gradle plugin and measurably reduces reflection costs across its own code and third-party libraries. Developers keep their source code and published dependencies. The build explains which calls it optimized and where runtime reflection remains.

This file owns the work order, checklists and acceptance criteria. [Architecture](architecture.md) records design decisions. [Quality and reliability](quality-and-reliability.md) records test procedures, measurements and failures. The [guide](https://heapy.github.io/reflekt/) and [operation table](https://heapy.github.io/reflekt/operations.html) describe shipped behavior. Examples of future APIs below are proposals.

## Delivery sequence

**Current work** — [Architecture 2.0](#architecture-20) and [Quality and reliability](#quality-and-reliability) are open. Fix observable differences first. Finish the [compiler mutation campaign](#mutation-testing) and [performance checks](#performance-regressions), then verify the integrated candidate. Defer new features and speculative optimizations until those results are in.

At `1777b518` the [compiler campaign and independent replay](quality-and-reliability.md#compiler-calibration) credited 1,171 of 3,579 sites against a minimum of 3,043. The bounded initialization search resolved all twelve timeouts in targeted trials. Use the [new public observations](generative-testing.md) in a fresh campaign. The [complete cost comparison](quality-and-reliability.md#13-performance-regressions) met the index and compilation targets but missed 29 budgets with 48 uncertain. Repeat acceptance on the [same revision](contributing.md#replaying-one-candidate) with the inherited member, suspend default and named invocation fixes.

[Format 42](architecture.md#changes-across-modules) resolves the inherited Kotlin projection differences on 2.4.21 and requires rebuilding providers and consumers together. At `9cf0ff11`, [K2 verification](https://github.com/Heapy/reflekt/actions/runs/52531436844), the [quality matrix](https://github.com/Heapy/reflekt/actions/runs/52531461470), [operation matrices](quality-and-reliability.md#15-operation-coverage) and [seed replay](quality-and-reliability.md#1-differential-fuzzing) passed. Both local [release rehearsals](quality-and-reliability.md#16-published-artifacts) at `ac2bd371` verified format 41 → 42 and Apple consumers. Recheck hosted [release](https://github.com/Heapy/reflekt/actions/runs/52531467048) and [portable](https://github.com/Heapy/reflekt/actions/runs/52531472619) jobs after runner cancellations.

The [incremental and frozen-child checks](quality-and-reliability.md#4-stateful-incremental-testing) now cover Kotlin declarations inherited through raw and parameterized Java parents. Across 801 Java and 588 Kotlin cases the remaining discrepancies involve [Full method bounds and array components](library-bugs.md#kotlin-reflect) (F22–F24). With the `b836952c` compiler, all 330 [generated signatures](generative-testing.md#declaration-controls) matched Full on both K2 versions with source and binary parents.

At `646b0741` [K2 verification](https://github.com/Heapy/reflekt/actions/runs/52541397250) passed. Review the [four-input compiler run](https://github.com/Heapy/reflekt/actions/runs/52541487089) and replay the [paired budgets](https://github.com/Heapy/reflekt/actions/runs/52541463811). The [primary run](quality-and-reliability.md#13-performance-regressions) at `057c99ae` passed the default call allocation checks but still missed Lite dispatch. [Linux retention](quality-and-reliability.md#7-memory-retention) passed on both Kotlin versions at `f71a1082` after the 2.5.0 heap trend.

| Order | Milestone | What must be demonstrated |
|---|---|---|
| 1 | [Architecture 2.0](#architecture-20) | A new operation stays local. Both K2 builds preserve behavior with every optional pass disabled. |
| 2 | [Quality and reliability](#quality-and-reliability) | All 16 areas have repeatable checks. The release candidate passes the required gates. |
| 3 | [Zero-overhead Reflection](#zero-overhead-reflection) | Existing operations approach direct Kotlin costs without changing semantics. |
| 4 | [Reflection completeness](#reflection-completeness) | Standard handles work across receiver types and precompiled boundaries. |
| 5 | [Universal indexing](#universal-indexing) | Discover and invoke providers in two unchanged Kotlin and Java JARs. |
| 6 | [Multiplatform reflection](#multiplatform-reflection) | Discover target-specific implementations from `commonMain` across library boundaries. |
| 7 | [Compile-time discovery and validation](#compile-time-discovery-and-validation) | Validate the linked contributor set and report both sources of a duplicate route. |
| 8 | [Extended metadata](#extended-metadata) | Generate a schema with defaults and documentation without executing initializers. |
| 9 | [Developer experience](#developer-experience) | IDE, CLI and build reports explain the same decisions. |
| 10 | [Reflection SDK and ecosystem](#reflection-sdk-and-ecosystem) | A router and a schema generator consume stable contracts without compiler dependencies. |
| 11 | [Whole-program optimization](#whole-program-optimization) | Accelerate real applications using precompiled libraries without source changes or upstream rebuilds. |
| Release | [First public release](#before-the-first-public-release) | Freeze the release ABI, reset the format once and verify upgrades before publication. |

The first external discovery example uses the standard handles from step 4. Steps 5 and 6 establish which declarations are available before step 7 validates a complete application. Step 8 supplies schema data. Extract SDK contracts only after concrete consumers exercise them. Capture real JVM baselines during step 5 and use the linked graph from step 7 to validate step 11. The release checklist applies to the first approved release scope.

## How to close a milestone

- Reproduce a defect, fix it and keep the regression test. Prove critical checks detect an intentional fault. Record upstream defects in [library bugs](library-bugs.md).
- Run [focused checks](quality-and-reliability.md#local-verification) while editing. Verify integrated changes in batches. Keep long campaigns off the fast path and report queue time separately from the [CI targets](quality-and-reliability.md#ci-targets).
- For each milestone ship a runnable consumer, name unsupported cases and attach repeatable evidence for the same candidate revision. Recheck the affected paths after fixes. A failed, cancelled or inconclusive run leaves its criterion open.
- Update the generated capability inventory whenever standard API coverage changes. Move examples into the guide only when they compile and run. Publish verified commits to `master`, check Actions and inspect the deployed Pages site.

## Architecture 2.0

[Milestone 1](https://github.com/Heapy/reflekt/milestone/1) · [Phase checks and evidence](architecture.md#acceptance-audit) · [Baseline](https://github.com/Heapy/reflekt/tree/b3aed5fc5fbef38a8e649a47406a275f5816a08d)

Keep the feature freeze through acceptance. The boxes below track implementation. Run the entire phase audit again on the closing revision.

- [x] **Phase 0 · Behavior.** Inventory signatures and public ABI. Compare the same programs with Full and Lite, including failures, evaluation order, side effects and clean versus incremental builds. Preserve the baseline measurements.
- [x] **Phase 1 · Contract.** Use typed flags and metadata completeness, immutable published tables, lazy construction, a versioned generated index and explicit compiler, linker and runtime compatibility checks.
- [x] **Phase 2 · Decisions.** Recognize complete Kotlin and Lite signatures centrally. Drive emission, STRICT, REPORT and the generated capability table from the same operation and resolution.
- [ ] **Phase 3 · Compiler.** Verify recognition, analysis, resolution, optimization and emission separately. Preserve exact member selection when optional passes are off. [Owner and inherited setter visibility](quality-and-reliability.md#4-stateful-incremental-testing) passed the disabled source history on both K2 targets. Repeat the dependency swaps and pass matrix together on the integrated revision.
- [x] **Phase 4 · Runtime.** Exercise metadata without the compiler. Share resolution, default and vararg binding, suspend dispatch, type substitution and access isolation. Verify cache publication and receiver lifetime.
- [x] **Phase 5 · Modules.** Keep compiler APIs out of the runtime and Full and Lite out of core. Launch a minimal application and independently test the optional fallback, Lite and DSL modules.
- [ ] **Phase 6 · Cost.** Complete the [paired comparison](#performance-regressions) against the original architecture, Full, Lite, Java reflection and direct calls where applicable. Against the original, verify warm calls and cold start within 5%, no extra allocation, at least 50% smaller compressed full indexes and at least 30% less clean compilation overhead. Report the advisory 200 KiB runtime target separately.
- [x] **Phase 7 · Enforcement.** Guard module and package boundaries, explicit public API, binary compatibility, generated ABI, pass isolation, registry completeness and consumer bytecode in CI.
- [x] **Control change.** Add [`KCallable.contextParameters`](architecture.md#control-change--kcallablecontextparameters) through the registry and shared parameter model. Verify the generated helper, diagnostics and capability row without a second Lite implementation.
- [ ] **Acceptance.** Review architecture, compiler transformations, runtime and concurrency, performance, tests, incremental compilation and public API independently. Resolve confirmed findings. Verify both Kotlin targets, the [migration guide](migration.html) and deployed documentation on the final candidate.

## Quality and reliability

[Milestone 2](https://github.com/Heapy/reflekt/milestone/2) · [Verification guide](contributing.md) · [Test evidence and limitations](quality-and-reliability.md)

A checked item means the check has a reproducible failure case and runs in CI. A passing threshold requires separate evidence on the candidate. Start with the first five investments below in order. Complete the remaining P0 checks, then P1 and P2. Section numbers link to the corresponding evidence even where the execution order differs.

### Differential fuzzing

P0 · [Evidence and controls for §1](quality-and-reliability.md#1-differential-fuzzing)

- [x] Extend the [deterministic generator](../integration/generate.py) with seeded generation of thousands of well-typed programs. Keep the existing cross product as a fast regression suite.
- [x] Run identical inputs in isolated processes against Full and, for applicable operations, Lite. Compare each original API with its transformed equivalent. Run Reflekt with all passes enabled, all disabled and each disabled individually.
- [x] Compare return values, exception types and causes, side effects, evaluation order and invocation counts. Preserve meaningful collection ordering. Normalize only unspecified differences.
- [x] Minimize failures by removing declarations, arguments and type complexity while preserving compilation and the same mismatch. Replay the reduced fixture on both supported compiler targets.

### Stateful incremental testing

P0 · [Evidence and controls for §4](quality-and-reliability.md#4-stateful-incremental-testing)

- [x] Extend the [consumer checks](../integration/check.sh) and [dependency replacement tests](../integration/dependency-update.sh) with 20–100 seeded edits per sequence.
- [x] Add, rename, move and delete declarations. Change packages, annotations, supertypes, generic arguments, visibility and constructors. Replace, remove and restore dependencies. Revert changes and recover from failed compilations.
- [x] After every edit, compare the incremental project with a clean build of the same sources in a separate directory. Disable the build cache for this comparison.
- [x] Compare execution, diagnostics, provider inventory, invokers and normalized bytecode. Retain raw diffs. Ignore only documented, nonsemantic debug attributes. Verify that deleted providers disappear.
- [x] Check the incremental compiler report against the expected invalidation set. Reduce a failing edit sequence to the shortest reproducible prefix and remove unrelated edits.

### Operation coverage

P1 · [Evidence and controls for §15](quality-and-reliability.md#15-operation-coverage)

- [x] Generate a coverage matrix keyed by the registry's complete signature, API surface and Kotlin version. Associate each cell with an executable test ID and its latest result.
- [x] Track positive, negative, differential, bytecode, incremental and adapter cases. Distinguish passed, failed, missing and justified inapplicable cases.
- [x] Fail a PR when a newly supported operation lacks required cases, a linked test disappears or an unsupported operation loses its diagnostic checks.
- [x] Use `KCallable.contextParameters` as the first end-to-end example. Verify that recognition, lowering, diagnostics and the generated capability table agree.

### Mutation testing

P0 · [Evidence and controls for §3](quality-and-reliability.md#3-mutation-testing)

- [x] Pilot PIT on JVM code where mutations map reliably to source. Add targeted compiler mutations for transformations that bytecode mutation misses.
- [x] Invert a modifier, remove an access or nullability check, swap two arguments, omit an incremental lookup, resolve the first overload and evaluate a receiver twice. Each seeded defect must fail a named test.
- [x] Publish surviving mutants with code locations. Report killed, survived, uncovered, timed-out and reviewed equivalent mutants separately. Require a reason for each exclusion.

### Gradle TestKit

P0 · [Evidence and controls for §5](quality-and-reliability.md#5-gradle-testkit)

- [x] Exercise every [TestKit scenario](quality-and-reliability.md#5-gradle-testkit) with a negative control that changes a real task input. Verify the consumer sees the change.

### Metamorphic testing

P0 · [Evidence and controls for §2](quality-and-reliability.md#2-metamorphic-testing)

- [x] For pure functions, positional calls agree with equivalent named calls using all required arguments.
- [x] Bound calls agree with unbound calls supplied the same receiver.
- [x] Subtyping is reflexive and transitive for supported types. Subtype and supertype checks agree in opposite directions.
- [x] Declared members appear in the corresponding complete member collection. Equal callable references have equal hash codes.
- [x] Disabling any optional transformation preserves results and evaluation traces. Include throwing receivers and arguments that make ordering observable.

### Concurrency

P0 · [Evidence and controls for §6](quality-and-reliability.md#6-concurrency)

- [x] Use Lincheck for stateful cache operations and JCStress for publication and visibility where applicable. Keep deterministic barrier-based integration tests for class loading.
- [x] Race first access, lookup, eviction and loader disposal. No thread may observe incomplete metadata or a callable from another registry.
- [x] Race access changes on equal but distinct handles. Verify isolation of permissions and document the semantics for a shared handle.
- [x] Exercise cyclic initialization, failed lazy initialization, coroutine cancellation and concurrent resumption. Assert bounded completion, documented retry behavior and exactly one terminal outcome. Capture thread dumps on timeout.

### Memory retention

P0 · [Evidence and controls for §7](quality-and-reliability.md#7-memory-retention)

- [x] Start with a separate JVM using `-Xmx64m -XX:MaxMetaspaceSize=96m`. Repeatedly load and release 1,000 class loaders and create one million bound references in batches.
- [x] Include private access, generic substitutions and Lite adapters. Track receivers and loaders with weak references and a `ReferenceQueue`. Retain a positive control deliberately.
- [x] Verify reclamation under bounded memory pressure and a stable retained heap after warm-up. Avoid assertions that require one GC request to collect a specific object. Capture JFR and heap diagnostics on reproducible failures.

### Failure injection

P0 · [Evidence and controls for §8](quality-and-reliability.md#8-failure-injection)

- [x] Cover missing and duplicate providers, incompatible formats, partially updated JARs, missing optional types, failed registration, throwing static initializers and recursive resolution.
- [x] For each fixture specify which failures are knowable at compile time. Assert the corresponding HYBRID, STRICT and REPORT decisions separately from runtime behavior.
- [x] Verify unrelated declarations remain usable where isolation is promised. Preserve the original failure cause and prevent publication of partial entries.

### Structural bytecode verification

P1 · [Evidence and controls for §9](quality-and-reliability.md#9-structural-bytecode-verification)

- [x] Add ASM `CheckClassAdapter` and run packaged consumers with `-Xverify:all`. Inspect descriptors, generic signatures, generated methods, synthetic classes and bootstrap method handles.
- [x] Scan supported STRICT fixtures for unexpected reflection calls and runtime artifacts for compiler API references. Keep an explicit allowlist for legitimate stdlib operations.
- [x] Check allocation sites in designated hot paths and confirm their runtime cost with JMH. Track synthetic classes per fixture.
- [x] Extend [large-class tests](../integration/stress.py) with proposed early warnings at 48 KiB of bytecode per generated method and 50,000 constant-pool entries per class. Test both sides of each partition boundary.

### IR and bytecode golden tests

P1 · [Evidence and controls for §10](quality-and-reliability.md#10-ir-and-bytecode-golden-tests)

- [x] For representative transformations keep the source, normalized IR fragment, bytecode assertions and expected coverage decision together.
- [x] Assert semantic properties such as one receiver evaluation, direct invocation and absence of runtime filtering. Normalize compiler-generated names and offsets. Keep version-specific expectations small and reviewed.

### Ecosystem fixtures

P1 · [Evidence and controls for §11](quality-and-reliability.md#11-ecosystem-fixtures)

- [x] Exercise Ktor routing, a DI container, a JSON serializer, an event bus and RPC handlers. Assert externally visible behavior including errors, defaults and suspension.
- [x] Include mixed Java/Kotlin projects, plugin-based applications with isolated loaders and precompiled third-party libraries. Distinguish code compiled with Reflekt from calls inside unchanged dependencies.
- [x] Extend the [closed application checks](../.github/workflows/closed.yml) with representative application paths after Android shrinking and GraalVM native compilation.

### Compatibility matrix

P1 · [Evidence and controls for §12](quality-and-reliability.md#12-compatibility-matrix)

- [x] Keep both supported DevKit targets on every PR. Add a non-blocking Kotlin EAP lane for early warnings.
- [x] Cover supported combinations of JDK 17, 21 and 25, HotSpot, OpenJ9 and GraalVM, Linux, macOS and Windows, x86-64 and ARM64.
- [x] Exercise minimum and current supported Gradle and Android versions. Include clean, incremental and cached builds.
- [x] Use pairwise coverage for routine runs. Pin and record exact versions. Identify untested combinations explicitly.

### Architecture checks

P1 · [Evidence and controls for §14](quality-and-reliability.md#14-architecture-checks)

- [x] Extend [module boundaries](../gradle/architecture.gradle.kts) with package cycle detection and negative fixtures that prove forbidden dependencies fail.
- [x] Verify recognition cannot emit IR, analysis does not mutate source IR, diagnostics consume resolution decisions and optimizations preserve eligibility.
- [x] Keep argument binding in core. Check that Full and Lite use the same invocation semantics.
- [x] Require each optional pass to have a disabled control. Require an explicit index format compatibility decision for every generated ABI change.

### Performance regressions

P1 · [Evidence and controls for §13](quality-and-reliability.md#13-performance-regressions)

- [ ] Extend the [performance budgets](architecture.md#performance-gates) with JIT inlining, allocation profiles, megamorphic sites, GC, retained metadata, Gradle daemon memory, compiler peak RSS and post-R8 DEX size.
- [x] Measure first access per class separately from JVM startup. Label filesystem cache state and reserve cold-cache comparisons for controlled hosts.
- [x] Test scaling with catalog size, members per class and classes touched. Track lookup cost, providers opened, retained metadata, clean generation time and files invalidated by a one-file edit.
- [ ] Compare baseline and candidate on the same host and JVM. Report uncertainty and rerun inconclusive regressions before blocking a change. The [repeat reader](contributing.md#replaying-one-candidate) verified 180 of 319 checks twice at `1777b518`. Repeat unresolved scopes on the integrated revision.

### Published artifacts

P2 · [Evidence and controls for §16](quality-and-reliability.md#16-published-artifacts)

- [x] Build twice from independent checkout paths with fixed toolchains. Compare artifact hashes and report differing ZIP entries.
- [x] Inspect JAR contents, POMs, Gradle Module Metadata, plugin markers, sources and Dokka output. Resolve each supported dependency combination in a clean external consumer.
- [x] Compile documentation examples and validate site links. Exercise index format upgrades and mismatched versions, including the documented rebuild procedure.

### Candidate acceptance

- [ ] Meet the [mutation thresholds](quality-and-reliability.md#3-mutation-testing) on the candidate. Require 90% for core and resolution, 95% each for type relations and argument binding, and 85% of all compiler sites across both K2 versions. For the compiler, count only reproducible changes to a public observation. Report surviving, uncovered and unresolved sites. A targeted pilot cannot close this gate.
- [ ] Replay every required operation cell on Kotlin 2.4.21 and 2.5.0. Explain each inapplicable case. Confirm the same semantics, diagnostics, provider inventory and bytecode after clean and incremental histories.
- [ ] Verify the [K2 matrix](../.github/workflows/gradle-build.yml), [quality campaign](../.github/workflows/quality.yml), paired costs and [release rehearsal](../.github/workflows/release-verification.yml) for one revision. Include Apple targets, shrunk Android applications and independent local publications. Attach raw results and independent review findings.

## Zero-overhead Reflection

**Goal** — bring eligible reflection calls close to direct Kotlin calls while preserving observable behavior. Keep the general invocation path for dynamic inputs. The targets below are research goals for this milestone. Existing [Architecture 2.0 performance gates](architecture.md#performance-gates) remain in force.

Start by profiling the existing invocation, discovery and metadata workloads together. Rank changes by application impact. Test each change against its disabled control and move on when a benefit cannot be reproduced.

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

- [ ] **Static queries** — precompute eligible [DSL selections](#compile-time-discovery-and-validation). Verify that the consumer performs no catalog scan or runtime predicate evaluation for fully resolved queries.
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

## Reflection completeness

**Goal** — let existing Kotlin code use standard reflection interfaces with predictable behavior when Full or Lite is absent.

- [ ] Use the [operation registry](../compiler/src/commonMain/kotlin/io/heapy/reflekt/plugin/recognition) to identify remaining gaps per Kotlin version and receiver type. Carry forward the `contextParameters` acceptance case from Architecture 2.0.
- [ ] Cover abstract receiver interfaces, property accessors, delegates, companion extensions, nullability transformations, default types and JVM erasure.
- [ ] Exercise private and internal top-level declarations, nested generic outer receivers, reified calls with known type arguments and incomplete member sets.
- [ ] Specify bidirectional Java mappings and lambda introspection. Return actual JVM objects where required. Document cases that require platform reflection or cannot be resolved from available metadata.
- [ ] Make generic and suspend top-level declarations searchable by annotation without supplying a function signature. Return inspectable handles even when invocation needs additional type information.

**Acceptance** — each newly supported signature has differential and negative tests, a coverage decision, a bytecode check and an automatically generated capability row. Test applicable Lite operations against Lite. Include a consumer that passes handles through base interfaces and a precompiled library whose internal calls cannot be rewritten.

## Universal indexing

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

## Multiplatform reflection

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

## Compile-time discovery and validation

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

## Extended metadata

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

## Developer experience

**Goal** — make every transformation and runtime dependency explainable at its use site.

- [ ] Expose machine-readable resolution decisions with source locations, matching declarations, fallback reasons and metadata retention paths.
- [ ] Build IntelliJ IDEA inspections for constants, direct calls, indexed lookups and platform fallback. Offer navigation, query previews and fixes for missing index contributors.
- [ ] Provide Maven and command-line examples that reuse compiler selection, index generation and linking contracts. Document differences in incremental support.

**Acceptance** — an IDE fixture and command-line REPORT agree on the same call sites. A developer can trace an unexpected fallback to a dependency and see which declaration retains a metadata group. A Maven consumer runs from a clean checkout without Gradle.

## Reflection SDK and ecosystem

**Goal** — let library authors describe discovery and validation using a stable API independent of Kotlin compiler internals.

- [ ] Expose a declarative subset for selecting declarations, projecting metadata, validating results and obtaining invokers. Diagnose unsupported expressions without executing arbitrary application code in the compiler.
- [ ] Prototype a router that projects annotated methods into route definitions. Reuse the same API for a schema generator as an independent consumer.
- [ ] Prototype data-class schemas, typed copy, map conversion, diff and patch. Test explicit nulls, omitted values, constructor-only properties and inaccessible constructors.
- [ ] Evaluate DI, configuration, event delivery, OpenAPI, GraphQL, CLI, RPC and MCP tool registration as external examples. Extract optional libraries only when examples demonstrate a reusable contract.

**Acceptance** — two independent libraries use published Reflekt APIs to generate working applications without importing compiler classes or shipping their own processors. Adding either library leaves the minimal runtime dependency graph unchanged for other consumers.

## Whole-program optimization

**Goal** — optimize reflection inside precompiled JVM dependencies. Universal indexing makes declarations discoverable. This step also rewrites the library code that consumes those declarations.

### Real applications first

Pin published artifacts and matching upstream tests. Profile these paths before choosing transformations. Treat each expected gain as a hypothesis.

| Library | Workload | Primary measurements |
|---|---|---|
| [Jdbi KotlinMapper](https://github.com/jdbi/jdbi/blob/4a4f74593297594ce9d366dbe131555df4f15e0c/kotlin/src/main/kotlin/org/jdbi/v3/core/kotlin/KotlinMapper.kt#L362-L365) | Run the existing H2 mapping tests, then stream large results with nested objects and writable properties through the cached mapper. | Rows/s and allocated bytes/row |
| [Jackson Kotlin](https://github.com/FasterXML/jackson-module-kotlin/blob/6fccb8685702a7d48a18960c335bf423cb142b90/src/main/kotlin/tools/jackson/module/kotlin/ValueCreator.kt#L52-L55) | Deserialize nested JSON arrays with a reused mapper. Exercise complete arguments, omitted defaults and explicit nulls. | Objects/s and allocated bytes/object |
| [Hoplite](https://github.com/sksamuel/hoplite/blob/8ed7a950769d2684bf5a4489e2b52f6dc82ea6b3/hoplite-core/src/main/kotlin/com/sksamuel/hoplite/decoder/DataClassDecoder.kt#L208) | Load nested configuration in fresh JVMs. Compare defaults, constructor selection and invalid-input diagnostics. | Time to first configuration, retained heap and packaged size |

### Implementation order

- [ ] Resolve the application runtime classpath, including transitive dependencies. Inventory reflection call sites and link them to indexed targets without loading user classes. Report unresolved edges and duplicate definitions.
- [ ] Share operation signatures, eligibility decisions and diagnostics between Kotlin IR and a JVM bytecode backend. Trace handles from lookup through parameter binding, access checks and invocation. Start with Jdbi constructors and setters.
- [ ] Use ASM in an opt-in, cacheable Gradle artifact transform. Write separate runtime artifacts, preserve original JARs and keep application-specific linking outside reusable per-JAR transforms. Verify that only one variant of each class reaches the runtime.
- [ ] Generate legal cross-module invokers and remove unused metadata only when reachability is proven. Cover Kotlin and Lite handles, Java mappings and eligible Java method and constructor calls. Preserve receiver identity, evaluation order, exceptions and access semantics.
- [ ] Preserve the original path for unknown targets in HYBRID. Diagnose unsupported sites in STRICT and identify the artifact, method, decision and reason in REPORT. Test signed and multi-release JARs, JPMS, isolated class loaders, proxies and dynamically loaded types. Never strip signatures to permit rewriting.
- [ ] Verify transformed bytecode and run matching upstream tests against the published and transformed artifacts. Compare clean, incremental and cache-restored outputs after dependency replacement, removal and reordering. Include a negative control that bypasses a rewrite.

**Acceptance** — run all three workloads with identical application sources and dependency versions in three configurations — stock, Reflekt with dependency rewriting disabled, and Reflekt with rewriting enabled. Verify equivalent outputs, failures and side effects. Prove the transformed sites execute and record fallback counts. Compare on the same host and JVM using independent forks and uncertainty intervals. Publish runtime, artifact size and build costs including regressions. Demonstrate a reproducible end-to-end gain attributable to dependency rewriting in at least one workload before claiming success. Report each library separately.

## Before the first public release

- [ ] Reset [`IndexFormat.VERSION`](../shared/io/heapy/reflekt/contract/IndexFormat.kt) to **0** once, after freezing the release ABI. Record format 0 as the first public [ABI baseline](../gradle/generated-index-abi.tsv) and preserve the snapshot history separately. Document the required rebuild of all indexed modules. Resume monotonically increasing versions for incompatible changes after release.
- [ ] Verify that the compiler, linker and runtime accept format 0 and reject missing versions and incompatible snapshot indexes, including when a future public version reuses a snapshot number.
- [ ] Rebuild and verify every indexed module from a clean checkout. Rehearse installation under `io.heapy.reflekt` from local repositories and verify published API documentation, migration instructions and examples.
- [ ] Obtain explicit release approval for the version and destinations before publishing to Maven Central or the Gradle Plugin Portal.

## Evidence from users

The original project's issues describe concrete use cases. An open upstream issue does not establish that the fork still lacks the entire capability. The sequence above follows implementation dependencies. These requests explain why the examples matter.

| Request | Remaining opportunity |
|---|---|
| [Java discovery #90](https://github.com/JetBrains-Research/reflekt/issues/90), [dependency selection #104](https://github.com/JetBrains-Research/reflekt/issues/104) | Index selected Java sources and dependency artifacts without requiring the plugin in their producers |
| [Generic function discovery #142](https://github.com/JetBrains-Research/reflekt/issues/142), [function information #140](https://github.com/JetBrains-Research/reflekt/issues/140) | Query top-level functions by annotation without knowing a function signature, then inspect the matches |
| [Cached queries #136](https://github.com/JetBrains-Research/reflekt/issues/136), [SmartReflekt across libraries #68](https://github.com/JetBrains-Research/reflekt/issues/68) | Precompute eligible queries across modules and invalidate results when contributors change |
| [IDE inspections #87](https://github.com/JetBrains-Research/reflekt/issues/87), [Maven #98](https://github.com/JetBrains-Research/reflekt/issues/98) | Explain what runs at compile time and support consumers outside Gradle |
| [Annotated classes in Kotlin Multiplatform](https://slack-chats.kotlinlang.org/t/16009621/if-i-d-like-to-retrieve-all-the-classes-marked-with-a-specif) | Automatically collect implementations on targets without JVM classpath scanning |
| [Default parameter values](https://discuss.kotlinlang.org/t/retrieve-default-parameter-value-via-reflection/7314) | Distinguish inspectable constants from expressions that run when a function is called |

Keep [incremental builds #69](https://github.com/JetBrains-Research/reflekt/issues/69) and [Kotlin version support #144](https://github.com/JetBrains-Research/reflekt/issues/144) as regression checks throughout the roadmap.
