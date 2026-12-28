# Compiler component observations

Use this diagnostic alongside the [consumer mutation campaign](../compiler_mutation/README.md). It checks intermediate Kotlin and K2 contracts directly. No result is imported into a consumer score.

Use the same JDK 17 build for run and verification. Prepare the versioned compiler JAR and local fixture dependencies with the Gradle commands in the consumer campaign. A run needs a fresh output directory.

```sh
jar=compiler/build/libs/reflekt-compiler-k250-2.0.0-SNAPSHOT.jar
out=build/reports/compiler-components/fast
set -o pipefail
python3 integration/compiler_components.py run --jar "$jar" --out "$out" | tee build/component-log.txt
id=$(tail -1 build/component-log.txt)
python3 integration/compiler_components.py verify --jar "$jar" --out "$out" --report-id "$id"
```

Keep the digest separately from the directory being verified. Verification regenerates the source inventory, Java probes and ASM variants and replays the saved stdout, stderr and class archives. It does not rerun the recorded trials.

| Option for run | Scope |
| --- | --- |
| `--profiles fast` (default) | Class operation metadata, batching, signature sizes and recognition keys |
| `--profiles empty` | Independent empty boundaries for batches and signatures |
| `--profiles typed --map-only` | Control reachability for every K2 input, without mutated trials |
| `--profiles compact defaults inline lookup scope shared` | Real K2 inputs. Select one or more names |
| `--positive` with `--profiles lookup` or lookup IDs | Separately check successful fusions when a different IR shape causes a trial failure |
| `--sites ID …` | Only the requested supported body IDs from the current inventory, using their primary input |

Each reached site runs in six fresh JVMs across both K2 versions. Use `--map-only` first on broad inputs. The typed checks compile the fixture on every trial. Their test-only extension reads K2 IR before lowering. The ordinary backend must emit the same classes as a separate compilation without the extension. The shared-reference check also verifies each proposed public descriptor in that ordinary class archive.

Keep `request.json`, `report.json` and `observations/` together. The report separates direct model calls, IR factory inputs, generic inline templates and K2 IR observations. Calling the generic inline template directly does not exercise the independent inlined copies.

A `phase_difference` requires matching controls against an independent answer table, the exact instrumented site, and the same changed value in the marked and two unmarked trials on both versions. Nonzero exits, timeouts, mismatched markers, altered backend output and disagreement never count. Inspect `trials` for the precise failure and `blocked` for harness or reproducibility problems. Empty inputs have a separate report so an exceptional boundary cannot be hidden by an ordinary result.
