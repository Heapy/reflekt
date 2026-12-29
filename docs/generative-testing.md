# Generative compiler testing for Reflekt

The [Kotlin script](../integration/signatures.main.kts) generates inherited JVM signatures, selects cases from mutation feedback and proposes smaller witnesses. The [driver](../integration/signature_testing.py) compares `kotlin-reflect` (Full) with Reflekt on both K2 versions. The [roadmap](roadmap.md#candidate-acceptance) owns the release criteria.

## Run locally

Use JDK 17 and Kotlin scripting 2.5.0. The script has no Maven dependencies. The first invocation compiles it. Subsequent invocations reuse the compiled script cache.

```sh
kotlinr integration/signatures.main.kts test
kotlinr integration/signatures.main.kts generate build/example 24 6 0 1 true substitutions
```

The first command verifies the grammar, reduction, guided selection and shard independence. The second generates sources from the directory, seed, count, shard, shard count, nullability flag and suite. Open `recipes.csv` for the seed, generator version and complete choices. `observations.tsv` maps each observation to a source file and line.

For differential execution, prepare the JAR and `mutationInputs` using the [campaign setup](../integration/compiler_mutation/README.md#run). The driver runs the generator once per batch. Every output directory must be new.

```sh
python3 -m unittest discover -s integration -p 'test_signature_testing.py'
python3 integration/signature_testing.py --platform-regression --out build/isolated
python3 integration/signature_testing.py --seed 21 --count 6 --nullability --out build/signatures
python3 integration/signature_testing.py --suite substitutions --seed 24 --count 6 \
    --nullability --binary --passes --out build/pass-matrix
python3 integration/signature_testing.py --suite defaults --seed 32 --count 3 \
    --binary --nullability --out build/signature-defaults
python3 integration/signature_testing.py --suite declarations --seed 2026363 --count 12 \
    --nullability --out build/signature-declarations
```

Pull requests run the isolated regression, six array cases, six substitution cases and twelve declaration cases on both targets. The declaration seed pins scalar, generic vararg and nested vararg controls in one batch. [Scheduled runs](../.github/workflows/quality.yml) use the daily seed, twelve cases per family, both parent layouts and every pass configuration. Existing fuzz, Lite, incremental, default-mask and metamorphic checks continue independently. For a full traversal set `--count` to the suite size and run `--shards 4 --shard N` for N from 0 to 3. Increasing the count or changing the partition preserves the program at a given ordinal.

## What is compared

Each suite specializes a Java or Kotlin parent directly or through an intermediate class. A recipe binds the argument type, initializer, method and applicable calls together. An integer overload records a different body.

| Suite | Shapes | Variation |
|---|---:|---|
| `arrays` (default) | 120 | String, invariant array or projected array. Vary zero to two extra dimensions, optional recursive method bound and vararg on an array. |
| `substitutions` | 96 | Nullable values, nullable arrays and components, nested projections, `in`, `out` and stars. Include Java methods whose only array is an input and Kotlin extension callbacks paired with ordinary functions of the same JVM shape. |
| `defaults` | 24 | Inherit a Kotlin method with 31, 32 or 33 value parameters. Omit pure defaults at zero-based slots 2, 30, 31 and 32 where present. The dispatch receiver has a reflection index but takes no mask bit. |
| `relays` | 50 | Inherit a Kotlin declaration through Java `Relay<U> extends Parent<U>`. Keep Kotlin nullability and nested projections across the Java type parameter. Vary rank, vararg and method bounds. |
| `declarations` | 40 | Compare a Kotlin method with explicit `T?` directly, through a Java type parameter and through Java `extends Parent<String>`. Pair the last case with the same method using `T`. |

Use `--suite mixed` to interleave the first four families. The first twelve cases include three from each. Exhausted lists drop out until all 290 shapes have appeared once. The separate `declarations` suite groups its controls in fours, starting with a scalar and varying rank, vararg and recursive bounds in later groups.

One physical batch supplies both builds. Java parents compile first. For a Java intermediate class, K2 reads its source and `javac` compiles it against the resulting Kotlin classes. `--binary` moves public Kotlin parents and their Java intermediate classes into a JAR with its own index. Java-only batches record a skipped extraction. The consumer must match its own Full build and extraction must preserve the Full transcript. `--passes` compares the enabled, disabled and six single-pass exclusions against the same reference. Compiler arguments, REPORT diagnostics, decisions, provider inventory, class hashes, raw logs and process costs stay in the output directory.

* The child reports recursive classifiers and projections, callable name and receiver, method bounds, vararg status and the extension marker on callback inputs. Compare `call` and `callBy` with direct Kotlin dispatch. Bind the named arguments in reverse map order after evaluating them in source order. [Trace.kt](../integration/fuzz/Trace.kt) captures values, cause chains, counts and ordered events.
* For defaults, compare the optional parameter indices and the entire invocation trace with every value supplied explicitly. Removing a required argument must raise `IllegalArgumentException` before the body runs.
* A transformed JVM has neither Full nor a fallback adapter. A missing provider, untransformed lookup, missing observation, reference rejection, timeout or failed process cannot count as agreement. The reference build uses Full on the same Kotlin version. These checks require the Full API. Lite retains its [own applicability checks](../integration/fuzz/programs.py).
* Type shapes include recursive `isMarkedNullable` observations by default. Use `--no-nullability` to repeat the original projection experiment. No generated result is normalized against the [upstream discrepancy ledger](library-bugs.md).

## Replay and reduce

`summary.json` retains every named difference. By default the first witness per layout is reduced for up to twelve attempts. Adjust `--witnesses` and `--steps` to investigate more. The reducer first isolates a program, then removes chunks in original order if the failure depends on the batch. It can drop unrelated observations, overloads, relays, method type parameters and varargs, then simplify rank and arguments. Invocation checks retain their direct call. Acceptance requires the same failing versions, pass configuration, operation and exact before/after observations. Both versions run again in fresh directories. Unstable results go to `quarantine`.

Use the [shared replay protocol](contributing.md#replaying-a-failure) on `failures/<layout>/<number>/{raw,reduced}/manifest.json`. Replay uses the saved sources even if generation has changed.

```sh
python3 integration/replay.py build/signatures/failures/source/1/reduced/manifest.json
```

The [isolated probe](../integration/compiler_oracles/platform/Full0.kt) reads four flags from [one Java method](../integration/compiler_oracles/platform/p0/Parent.java). At `ec10793a` both versions of Full returned four false values. Reflekt returned four true values for the tag, array return, array component and method bound. The [platform fix](quality-and-reliability.md) at `4a33708e` made the saved failure replay as `CLEAN`. This was a product defect and receives no mutation credit.

The four `declarations` controls exposed a second product defect at `c052c0e3`. Both targets lost the question mark on the input and result of Kotlin `fun probe(tag: String, x: T?): T?` inherited through Java `class Relay extends Parent<String>`. Dropping the relay or the explicit `?` removed the difference. Direct calls, `call` and `callBy` still accepted null. The minimized input observation reproduced independently and replayed as `CLEAN` after the [relay fix](../integration/compiler_oracles/KotlinRelays.kt) at `b836952c`. All 40 declaration cases matched Full in both layouts with that compiler.

## Compare mutation feedback

To test one batch against specific decisions, pass comma-separated IDs from the current compiler inventory. This uses the campaign's paired controls and a separate output directory. The following selection targets Kotlin nullability through Java at `b836952c`.

```sh
sites=9386d106374bbdd1bcec158d,ae49c46c465a27866b6a21f4
sites=$sites,64b13c35c15e44b1283abaf4,245c345f31c7b8cae40ae9b2
python3 integration/signature_testing.py --sites "$sites" --suite declarations \
    --seed 2026363 --count 12 --budget 720 --out build/declaration-sites
```

Inspect `batch/results.json` for each site's reach, status and changes. `summary.json` reports confirmed detections. Surviving and unreached sites are valid outcomes. An unresolved trial or an exceeded budget fails the run.

```sh
python3 integration/signature_testing.py --corpus build/declaration-sites/batch \
    --reduce-site 9386d106374bbdd1bcec158d --observation p10.input \
    --out build/nested-site
```

Use a fresh [targeted array audit](../integration/compiler_oracles/README.md) with at least two paired survivors and a paired value change. The four `signatureTokens` sites below provide a short comparison. Select replacements from `inventory.tsv` when the compiler changes. An audit with survivors or a disagreement exits nonzero. Inspect both sets of receipts before proceeding. The experiment excludes disagreements and rejects stale evidence.

```sh
jar=compiler/build/libs/reflekt-compiler-k250-2.0.0-SNAPSHOT.jar
sites=070fe32ea747cd92b3c3990f,0835bb8e7243ae7f3378e4cf,84a96075d50f8ba4f042bc6e
sites=$sites,97b5cb85de89b19017379737
# For the twelve-site run, use revision 22da005d and uncomment all three lines.
# sites=$sites,224458fec36accc23fe3ced5,37543b552103eabbaf89b05a,414524d428a6e0ebb5f81a51
# sites=$sites,57fb50ea27ba66695a437066,841c7433994ef7c2206c3a06,462139704274b24f0c980ba4
# sites=$sites,449de40f171221e6121a0555,f338e645a32338e7e48498b3
python3 integration/compiler_audit.py --jar "$jar" --out build/fixed java-arrays="$sites"
python3 integration/signature_testing.py --audit build/fixed --suite mixed \
    --nullability --seed 20261229 --count 12 --budget 720 --out build/comparison
```

1. The [experiment](../integration/signatures/experiment.py) rebuilds the exact campaign inventory, checks the compiler, sources and classpaths, and reconciles array receipts with logs and compiled artifacts. `inventory.json` records each source decision and both outcomes. The driver alternates sorted sites within each outcome between training and evaluation.
2. Compare the unmodified plugin with Full on both targets before instrumenting a batch. A product difference stops the experiment and saves ordinary replay manifests under that batch's `failures/` directory. Kotlin recipes can be reduced. Existing generator fixtures and site replays are confirmed from their saved sources.
3. Only paired reach schedules a mutant. A shared public difference must repeat without instrumentation, with matching bytecode, and the original control must be restored. Application exceptions, disagreement, budget exhaustion and execution errors stay separate.
4. On the next seed, compare the [current hierarchy and type families](../integration/generate.py), unguided composition and guided selection. The selector weights features from paired training witnesses, maximizes new feature combinations and reserves at least one unguided case. Without a paired training witness, selection uses feature diversity alone. `frozen.json` pins all three corpora before evaluating any of them.
5. Read `comparison.json` alongside each arm's `results.json`. New, retained and lost sites are relative to the fixed probe on the same split. `observability.tsv` shows which batches reached each site across the full inventory, including sites outside the experiment. Generation, compilation and execution have separate elapsed and CPU times. Training and reduction are separate costs. The equal compiler-time ceiling includes controls. A running trial and control restoration can finish past the ceiling. Over-budget or unresolved comparisons exit nonzero.
6. To minimize a paired witness, choose a `value_change` from `results.json` in `training`, `unguided` or `guided`. Each accepted proposal must reproduce the exact observation on both targets at the same site with clean controls. Keep the comparison and reduction directories together. Only a fresh complete [campaign](quality-and-reliability.md#3-mutation-testing) establishes the compiler score.

```sh
python3 integration/signature_testing.py --corpus build/comparison/training \
    --reduce-site 070fe32ea747cd92b3c3990f --out build/site
python3 integration/signature_testing.py --replay-site build/site --out build/site-replay
```

The reducer targets the first difference by default. Choose `--observation p4.bounds` for a particular response when the same mutation changes several. Site replay takes the confirmed sources from the reduction directory, checks the compiler inventory and JVM, then runs the controls and both mutant forms again.

## Pilot evidence

The Kotlin generator produced all 120 shapes across four shards with seed 5. All 840 named observations per compiler agreed on the projection contract. The six cases at seed 21 matched across all eight pass configurations with source and extracted Kotlin parents. These runs used the `35995e1b` compiler. After the format 42 change, the six-case source regression passed again. The separate nullability failure reduced to one case and [replay](../integration/replay.py) returned `REPRODUCED`.

In the first six-site audit on `35995e1b`, seed 22 retained both held-out positive controls with either composition strategy. The existing generator missed both. All three missed the held-out survivor. Training took 187.6 compiler seconds against a 180-second ceiling, so the comparison failed its budget check.

At `ec10793a` two of six sites disagreed between K2 versions. On the remaining held-out sites, both composition strategies retained the one positive control and missed the survivor. The current generator missed both. All arms fit the 180-second budget. The reduced control required two Java array dimensions around an `Array<out String>` replacement. Both mutations of the parameter scans survived because the generated methods returned the input type and had no callback marker to preserve.

The generator at `d76df025` separates those inputs from the return type using the `4a33708e` compiler. All 96 substitution cases across four shards with seed 35 matched Full, including 776 observations per compiler. The targeted experiments below revisit known gaps. Their sites cannot establish performance on unseen compiler decisions.

The fixed array audit detected two sites and left five survivors. Training on seed 61 detected two survivors and retained its positive control. A fourth site had no paired reach. The three seed 62 batches were frozen before evaluation.

| Eight programs per batch | Detected previous survivors | Retained positive controls | Compiler seconds | Compiler CPU seconds |
|---|---:|---:|---:|---:|
| Training | 2/3 | 1/1 | 325.4 | 209.2 |
| Existing hierarchy and types | 0/2 | 0/1 | 282.6 | 135.2 |
| Unguided substitutions | 2/2 | 0/1 | 198.8 | 189.2 |
| Guided substitutions | 2/2 | 1/1 | 191.4 | 193.9 |

Both composition strategies identified lost extension markers and incorrect Java nullability. Only the guided batch retained the array variance control. Training exceeded the 300-second ceiling, so the overall comparison failed its budget check. Elapsed and CPU rankings differ. This run establishes no efficiency advantage or change to the full campaign score.

The existing `receiver-types` and `platform-types` profiles already detected the marker and nullability changes. Both the array and platform probes missed `070fe32ea747cd92b3c3990f`. Reduction and independent replay isolated a Java method with a `T[]` input and a `String` return. The [permanent check](../integration/compiler_oracles/PlatformTypes.kt) now detects that mutation on both targets. Only the input variance changes, from `INVARIANT` to `OUT`.

A separate follow-up reached the missed `bindings` site `f338e645a32338e7e48498b3`. With a Kotlin `Parent<T>` and a `String?` argument, the mutant preserved the input for direct inheritance and a Kotlin intermediate class. Through Java `Relay<U> extends Parent<U>`, both targets lost the question mark. This observation motivated the `relays` suite and is excluded from the frozen comparison.

### Mixed families

The twelve-site audit at `22da005d` had seven paired survivors, two paired positive controls and three inconclusive mutant compiler errors. Seed 20261229 supplied training. Seed 20261230 supplied all three evaluation batches. Each batch used twelve cases and a 720-second compiler budget.

| Batch | Detected survivors | Retained controls | Sites reached on both targets | Compiler seconds | Compiler CPU seconds |
|---|---:|---:|---:|---:|---:|
| Training | 4/4 | 1/1 | 1,812 | 252.9 | 341.5 |
| Existing hierarchy and types | 0/3 | 0/1 | 1,778 | 142.8 | 148.2 |
| Unguided mixed | 3/3 | 1/1 | 1,812 | 526.8 | 338.2 |
| Guided mixed | 3/3 | 1/1 | 1,805 | 410.3 | 315.7 |

Both mixed strategies detected the same held-out mutations. Guidance showed no additional detection in this sample. Elapsed times include contention with other builds. Reach counts cover all 3,726 inventoried sites. The fixed probe reached 1,367, including 40 that neither mixed evaluation batch reached. Keep the fixed probe.

Reduction of `224458fec36accc23fe3ced5` isolated a Java `<E extends Comparable<? super E>> T probe(E tag, T x)` inherited by a Kotlin child of `Parent<String>`. Only the bound observation was needed. Independent replay confirmed that both mutant compilers marked `Comparable` and `E` nullable.

### Declaration controls

At `c052c0e3`, all 290 mixed cases at seed 42 matched Full across eleven shards, with 2,400 observations per compiler and layout. Recompiling the consumers at `b836952c` against the same sources and archived parents preserved the observations, provider lists and decision sites. The twelve `declarations` cases at seed 2026363 matched Full across both layouts and all eight pass configurations.

The four-site command above took 408.8 compiler seconds. Mutation `9386d106374bbdd1bcec158d` reproduced the scalar defect and lost nullability in a nested vararg array. Mutation `ae49c46c465a27866b6a21f4` also added a spurious question mark to a non-null generic vararg element. Both changes repeated on both targets. The other `reflectedType` site survived and the `erasedKotlinType` site was unreached.

The `p10.input` witness needs `vararg x: Array<T?>`. Removing `vararg` still exposed the missing question mark but changed the outer projection from `OUT` to `INVARIANT`. The reducer rejected that change to preserve the original observation.

On the same 3,804-site inventory, the [multi-probe suite](../integration/compiler_profile_suite.py) and the generated batch reached 1,713 common sites on both targets. The suite reached 943 additional sites. The batch reached 37 additional sites, including the detected `bindings` mutation `ae49c46c465a27866b6a21f4`.

## Design decisions

The standalone Kotlin script keeps the bounded grammar and reduction rules out of published artifacts. It runs once per batch. With a warm script cache the three twelve-case Kotlin batches took 1.7–1.9 seconds each to generate and 253–527 seconds each to compile. The directory protocol lets the existing JVM runner, paired mutation machinery and failure replay operate on identical files without a new Gradle publication or consumer dependency.

The bounded hierarchy keeps declaration identity stable during reduction. The [incremental runner](../integration/stateful.py) still owns edit histories. A transformation needs a negative control and a recorded reason when inapplicable. For example, an internal Kotlin parent cannot move to another module while preserving visibility.
