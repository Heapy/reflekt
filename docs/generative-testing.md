# Generative compiler testing for Reflekt

**Preliminary design.** The implementing agent may revise this design during implementation without prior approval to improve defect detection, reproducibility or testing cost. This includes changing the module boundary, language, API, algorithms and rollout order. Record the evidence and update this document when a decision changes. The [roadmap](roadmap.md#candidate-acceptance) owns the acceptance criteria. This proposal grants no permission to relax them.

## What should improve

Find reflection discrepancies that existing fixtures miss. Turn each reproducible discrepancy into a small regression test. Use surviving compiler mutations to identify combinations of language features and observations worth generating next.

Reflekt already has [seeded programs](../integration/generate.py), [source rendering](../integration/fuzz/programs.py), a [typed reducer](../integration/fuzz/reducer.py), [metamorphic checks](../integration/metamorphic.py) and [offline verification](../integration/generated_matrix.py). Keep these as controls. The first experiment should establish whether composing features and selecting inputs by mutation results improves detection at equal compute cost.

## First experiment

Start with inherited signatures across a Kotlin or Java parent and a Kotlin child. Use the existing [array probe](../integration/compiler_oracles/ArrayViews.kt) as a fixed regression and a positive control.

1. Freeze a compiler JAR, both K2 toolchains, a mutation inventory and the current fixture results. Select a group of surviving sites in signature generation and type substitution. Reserve some sites and fresh seeds for evaluation.
2. Generate legal variations of one hierarchy. Vary the parent language, a direct or intermediate parent, an array dimension, a projected or invariant type argument and a method type parameter. Include plain signatures as controls.
3. Observe the input and return type recursively, the selected declaration where exposed, method bounds, vararg status and an invocation with a distinguishable result. Check that the generated call actually used the intended Reflekt path.
4. Compare the current generator, unguided composition and mutation-guided selection under the same compiler time budget. Use the same held-out sites for evaluation. Keep costs for generation, compilation, execution and reduction separately.
5. Replay the smallest new witnesses independently on both compilers. Promote stable cases through the [compiler oracle workflow](../integration/compiler_oracles/README.md). Preserve version-specific product bugs even when they earn no paired mutation credit.

Expand after demonstrating a new reproducible defect or a previously surviving mutation caught on both targets. If the experiment finds neither, inspect missed paths and weak observations before adding more generators.

## Proposed test-only module

Prototype a Kotlin/JVM module named `:reflekt-testing` under `testing/`. Keep its dependencies out of published artifacts and consumer classpaths. Start with one module and internal packages. Let the existing Python infrastructure own compilation, execution and CI evidence during the pilot. Exchange versioned recipes, source files and manifests through a directory so the generator can run once per batch.

| Responsibility | Contract |
|---|---|
| Model | Represent modules, declarations, type parameters, references, calls and edits with stable IDs. Resolve references by ID so renaming and reduction preserve identity. |
| Generator | Build a valid declaration graph, then choose applicable calls and observations. Track remaining depth, declarations, arguments and modules. Record each choice needed for replay. |
| Renderer | Produce deterministic Kotlin and Java files, a module dependency order and a map from observation IDs to source locations. Keep compiler internals out of the model. |
| Runner | Compile identical inputs for each reference and transformed pair. Isolate engine classpaths, record pass settings and retain raw logs. |
| Oracle | Compare typed observations by operation, target, API surface and execution path. Return a structured difference with a stable failure identity. |
| Reducer | Propose smaller valid recipes and retain only changes that reproduce the same difference under the same controls. |
| Corpus | Deduplicate recipes, retain small witnesses and track which semantic cases and mutation sites each one exercises. |

Use the smallest interface needed for a working experiment. The following Kotlin sketch illustrates the intended separation. The names are provisional.

```kotlin
val family = inheritedSignature(
    parent = choice(kotlinParent(), javaParent()),
    argument = choice(stringType(), projectedArray(stringType())),
    relayDepth = 0..2
)

property("inherited signature and invocation") {
    generate(family)
    observe(parameterTypes(), returnType(), bounds(), varargFlag(), invocationTrace())
    compare(full(), reflekt())
    transform(extractParentToJar(), whenApplicable = preservesVisibility)
    shrink(preserve = sameObservationAndDifference)
}
```

## Generation and comparison rules

Build types from in-scope parameters and satisfied bounds. Choose overrides from the visible parent members. Check nullability, variance, JVM signature clashes and argument applicability before rendering. Keep intentionally invalid programs in a separate diagnostic suite. Count unexpected reference compilation failures as generator failures and save their recipes.

Compare each transformed API with its own unmodified reference on the same Kotlin version. Use Lite only for operations that it supports. Use direct Kotlin calls for independent checks of dispatch and side effects. Keep [known upstream discrepancies](library-bugs.md) scoped to the exact fixture, version and observed outcome.

Capture values, exception types and causes, invocation counts, side effects and evaluation order. Preserve specified collection order. Record public diagnostics, selected providers and relevant bytecode separately so an unexpected fallback cannot silently pass. A missing observation, failed build or timeout must remain visible.

| Property | Preconditions | Expected relation |
|---|---|---|
| Pass isolation | The call is supported in both builds. Verify the pass configuration in compiler evidence. | Public behavior agrees with the reference with all passes enabled, all disabled and each disabled individually. |
| Source versus binary parent | Extraction preserves visibility, ABI and relevant annotation retention. | The callable signature, dispatch and invocation trace agree. Check each build's expected provider independently. |
| Incremental recovery | Apply the same valid final edit to an incremental workspace and a clean copy. | Values, diagnostics, provider inventory and normalized bytecode agree. |
| Default invocation | Omitted parameters have pure defaults and the explicit call supplies the same values. | Results and receiver evaluation counts agree. Exercise both sides of mask boundaries. |

Add a negative control for each relation. For example, changing a parent from public to internal across a module boundary must make the extraction property inapplicable. Record why a transformation was skipped.

## Mutation-guided search

Read the [paired campaign](../integration/compiler_mutation/README.md) inventory for the exact compiler artifact. Group survivors by source decision and observed outcome. Separate sites with no paired reach, exercised sites with unchanged output and inconclusive trials.

- For unreached sites, vary the program structure or dependency layout until clean controls reach the decision on both targets.
- For reached survivors, vary discriminating inputs and observations. For example, two overloads returning the same constant conceal incorrect selection. Give them distinct return values and record which body executed.
- For failures and timeouts, retain the evidence and investigate independently. Keep mutation grading in the existing campaign.

Run cheap control coverage first. Try relevant mutants only for promising recipes. Prefer recipes that expose a new public difference or cover a new combination of operations and language features. Reserve part of each batch for fresh unguided cases. Freeze the selected corpus before evaluation to prevent feedback from held-out results.

Track unique newly detected sites, previously detected sites lost, previously unreachable sites reached, distinct confirmed product defects and CPU time per new witness. Report paired results separately from single-version results. Only a fresh complete campaign can establish the [compiler mutation score](quality-and-reliability.md#3-mutation-testing).

## Reduction, replay and CI

Derive each case from a generator version, seed and ordinal independent of shard count. Save the recipe and rendered sources so an old failure survives generator changes. Reuse the [failure replay protocol](contributing.md#replaying-a-failure) and extend its manifest only where necessary.

1. Give each program a unique package and observation IDs. Compile compatible programs together. Separate incompatible classpaths, compiler flags and edit histories. Measure throughput and peak memory before setting batch sizes.
2. Reproduce a failing program in isolation. If it only fails in a batch, reduce the batch first and preserve any required order or shared state.
3. Remove unrelated edits, modules, declarations and arguments, then simplify types and expressions. Recheck validity and the original failing operation after every accepted change. For a mutation witness, require the original site and both clean controls to remain valid.
4. Replay the reduced case from a clean directory. Keep raw and reduced inputs, toolchain and artifact hashes, observations, reduction history and the exact replay command. Quarantine unstable cases with their evidence.
5. Commit reviewed minimal regressions. Store exploratory batches in CI artifacts. Retain independent witnesses for distinct bugs even when they kill the same mutant.

Use a focused local run during development, a deterministic regression subset on pull requests and seeded exploration in scheduled batches. Preserve the [current CI coverage](quality-and-reliability.md#1-differential-fuzzing) while comparing implementations. Test the framework itself by injecting a wrong projection, dropping an observation and replaying the same seed with different shard counts. The first two checks must fail for the intended reason and the last must produce identical per-case sources.
