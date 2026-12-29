# Generative compiler testing for Reflekt

The [Kotlin script](../integration/signatures.main.kts) generates inherited JVM signatures, selects cases from mutation feedback and proposes smaller witnesses. The [driver](../integration/signature_testing.py) runs Full and Reflekt on both K2 versions. This is a test-only experiment. The [roadmap](roadmap.md#candidate-acceptance) owns the release criteria.

## Run locally

Use JDK 17 and Kotlin scripting 2.5.0. The script has no Maven dependencies. The first invocation compiles it. Subsequent invocations reuse the compiled script cache.

```sh
kotlinr integration/signatures.main.kts test
kotlinr integration/signatures.main.kts generate build/example 21 6
```

The first command verifies the grammar, reduction, guided selection and shard independence. The second writes a standalone source batch. Open `recipes.csv` for the seed, generator version and complete choices. `observations.tsv` maps each observation to a source file and line.

For differential execution, prepare the JAR and `mutationInputs` using the [campaign setup](../integration/compiler_mutation/README.md#run). The driver runs the generator once per batch. Every output directory must be new.

```sh
python3 -m unittest discover -s integration -p 'test_signature_testing.py'
python3 integration/signature_testing.py --seed 21 --count 6 --out build/signatures
python3 integration/signature_testing.py --seed 21 --count 6 --binary --passes --out build/pass-matrix
```

Pull requests run the first six cases on both targets. [Scheduled runs](../.github/workflows/quality.yml) use the daily seed, twelve cases, both parent layouts and every pass configuration. Existing fuzz, Lite, incremental, default-mask and metamorphic checks continue independently. Use `--count 120 --shards 4 --shard N` for a full traversal in four batches, with N from 0 to 3. Increasing the count or changing the partition preserves the program at a given ordinal.

## What is compared

The grammar has 120 legal shapes. A Java or Kotlin parent takes a type variable, the child specializes it directly or through a generic relay, and the argument is a string, invariant array or projected array. A method can have a recursive bound and zero to two extra array dimensions. Only an array can become a vararg. An integer overload records a different body. The argument type and invocation expression come from the same recipe.

One physical batch supplies both builds. Java parents compile first. `--binary` additionally moves public Kotlin parents into a JAR with its own index. Java-only batches record a skipped extraction. The consumer must match its own Full build and extraction must preserve the Full transcript. `--passes` compares the enabled, disabled and six single-pass exclusions against the same reference. Compiler arguments, REPORT diagnostics, decisions, provider inventory, class hashes, raw logs and process costs stay in the output directory.

* The child reports recursive classifiers and projections, callable name and receiver, method bounds, vararg status and invocation. A direct Kotlin call independently checks dispatch, returned contents and evaluation order. [Trace.kt](../integration/fuzz/Trace.kt) captures values, cause chains, counts and ordered events.
* A transformed JVM has neither Full nor a fallback adapter. A missing provider, untransformed lookup, missing observation, reference rejection, timeout or failed process cannot count as agreement. The reference build uses Full on the same Kotlin version. These checks require the Full API. Lite retains its [own applicability checks](../integration/fuzz/programs.py).
* The projection experiment keeps platform nullability separate. `--nullability` adds recursive `isMarkedNullable` observations. No generated result is normalized against the [upstream discrepancy ledger](library-bugs.md).

## Replay and reduce

`summary.json` retains every named difference. By default the first witness per layout is reduced for up to twelve attempts. Adjust `--witnesses` and `--steps` to investigate more. The reducer first isolates a program, then removes chunks in original order if the failure depends on the batch. It can remove an overload, relay, method parameter or vararg and simplify rank and type arguments. Acceptance requires the original target, pass configuration, operation and exact before/after observation. Both versions run again in fresh directories. Unstable results go to `quarantine`.

Use the [shared replay protocol](contributing.md#replaying-a-failure) on `failures/<layout>/<number>/{raw,reduced}/manifest.json`. Replay uses the saved sources even if generation has changed.

```sh
python3 integration/signature_testing.py --seed 21 --count 2 --nullability --out build/platform
python3 integration/replay.py build/platform/failures/source/1/reduced/manifest.json
python3 integration/signature_testing.py --platform-regression --out build/isolated
```

**Open product defect.** The [isolated probe](../integration/compiler_oracles/platform/Full0.kt) reads four flags from [one Java method](../integration/compiler_oracles/platform/p0/Parent.java). At `35995e1b` both versions of Full returned four false values. Reflekt returned four true values for the tag, array return, array component and method bound. The probe fails until they agree. Neither the projection controls nor mutation totals treat this difference as a detection.

## Compare mutation feedback

Use a fresh [targeted array audit](../integration/compiler_oracles/README.md) with at least two paired survivors and a paired value change. The following six body IDs are from the `35995e1b` compiler. When they change, select current `signatureTokens` and `withJavaVariance` sites from `inventory.tsv`. An audit with survivors exits nonzero. Inspect the outcomes before proceeding.

```sh
jar=compiler/build/libs/reflekt-compiler-k250-2.0.0-SNAPSHOT.jar
sites=c52ca9d6c94ec619a5c08724,530551f11815c1293ac877aa,84a96075d50f8ba4f042bc6e
sites=$sites,97b5cb85de89b19017379737,070fe32ea747cd92b3c3990f,0835bb8e7243ae7f3378e4cf
python3 integration/compiler_audit.py --jar "$jar" --out build/fixed java-arrays="$sites"
python3 integration/signature_testing.py --audit build/fixed --seed 21 --count 6 \
    --budget 180 --out build/comparison
python3 integration/signature_testing.py --corpus build/comparison/unguided \
    --reduce-site c52ca9d6c94ec619a5c08724 --out build/site
```

1. The [experiment](../integration/signatures/experiment.py) rebuilds the exact campaign inventory, checks the compiler, sources and classpaths, and reconciles array receipts with logs and compiled artifacts. `inventory.json` records each source decision and both outcomes. Alternate sorted sites within each outcome between training and evaluation. Exclude inconclusive results from selection.
2. Run clean and instrumented controls first. Only paired reach schedules a mutant. A shared public difference must repeat without instrumentation, with matching bytecode, and the original control must be restored. Application exceptions, disagreement, budget exhaustion and execution errors stay separate.
3. On the next seed, compare the [current hierarchy and type families](../integration/generate.py), unguided composition and guided selection. The selector weights features from paired training witnesses, maximizes new feature combinations and reserves at least one unguided case. `frozen.json` pins all three corpora before evaluating any of them.
4. Read `comparison.json` alongside each arm's `results.json`. New, retained and lost sites are relative to the fixed probe on the same split. Generation, compilation and execution have separate elapsed and CPU times. Training and reduction are separate costs. The equal compiler-time ceiling includes controls. A running trial and control restoration can finish past the ceiling. Over-budget or unresolved comparisons exit nonzero.
5. For a paired witness, `--reduce-site` repeats the original site, clean controls and exact observation on both targets for every candidate. Preserve the comparison and reduction directories together. Only a fresh complete [campaign](quality-and-reliability.md#3-mutation-testing) establishes the compiler score.

## Design decisions

Use a standalone Kotlin script for the bounded grammar instead of publishing a testing module. The only required inputs are the seed, recipes and optional training witnesses. A directory lets the existing JVM runner, paired mutation machinery and failure replay operate on identical files without adding a consumer dependency. The reduced Java discrepancy established that recursive observation adds coverage beyond the fixed array projection probe.

Keep the general graph model, additional declaration families and new incremental and default-invocation properties out of this pilot. Before expanding, inspect missed paths and weak observations. Future transformations need a negative control and a recorded reason when inapplicable. For example, an internal Kotlin parent cannot move to another module while preserving visibility.
