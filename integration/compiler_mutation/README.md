# DevKit compiler mutation campaign

This campaign mutates the compiler plugin artifact consumed by both K2 versions. It is independent of the targeted [seeded checks](../mutation/README.md) and JVM core PIT.

## Acceptance

The mandatory minimum is **40%** of all compiler body sites. **85%** is the long-term engineering target. Missing the target alone never fails a merge. [The grader](evidence.py) rounds each required kill count up with integer arithmetic. For 4,421 bodies the two requirements are 1,769 and 3,758. No displayed percentage is used for grading.

The [paired hybrid campaign](../compiler_oracles/alternatives.md#current-compiler-gate) and full census both write `summary.json` with `current_score`. Read `minimum`, `target`, `killed`, `more_needed` and `more_to_target` as counts. `passed` records minimum acceptance and `target_met` records target attainment. Both require eligible, unblocked evidence. Targeted runs and pilots can satisfy neither. Review failures even when a shortfall is zero.

Replay archived campaigns with the original dispatch checkout and pins. The former 85% gate still determines their historical results.

## Run

Use JDK 17 from the repository root. Build the unchanged plugin and its local dependencies once. The second Gradle invocation resolves the compiler, Full oracle and application classpaths.

```sh
./gradlew :reflekt-compiler:k250Jar :reflekt-core:publishAllPublicationsToFixtureRepository \
  :reflekt-runtime:publishAllPublicationsToFixtureRepository :reflekt-dsl:publishAllPublicationsToFixtureRepository
./gradlew -p integration/compiler_mutation mutationInputs
python3 -m unittest discover -s integration -p 'test_compiler*.py'

jar=compiler/build/libs/reflekt-compiler-k250-2.0.0-SNAPSHOT.jar
out=build/reports/compiler-mutation/pilot
python3 integration/compiler_campaign.py plan --jar "$jar" --out "$out"
for shard in 0 1 2 3
do
  python3 integration/compiler_campaign.py run --jar "$jar" --out "$out" --shards 4 --shard "$shard"
done
python3 integration/compiler_campaign.py merge --jar "$jar" --out "$out" --shards 4
```

For parallel workers distribute the same control JAR, sources, resolved dependency artifacts and `plan.json`. Each worker needs its own local `inputs.json` with resolved paths. Collect the complete `part-*` directories under the plan folder. A rerun needs a fresh output directory. Merge recalculates the plan from the control, checks the exact shard membership and replays the raw evidence.

The plan pins the Java vendor, runtime and VM versions, OS, CPU architecture and compiler timeout. Use the same JDK build and `--timeout` in seconds for plan, run and merge. The default is 90 seconds. The application limit is the smaller of that value and 30 seconds.

A full census uses a fresh directory and `--population full` on all three commands. Only its final merge accepts `--gate`. This makes a missed minimum fail the process. Harness errors and unstable results always fail the census merge.

## Isolated workers

Run the Gradle preparation above once on the dispatcher. Pin the same source revision, JDK 17 and Python 3.10+ for every worker. Choose the worker count from a pilot on the target hardware. This example partitions the complete population across 24 workers.

```sh
bundle=build/compiler-control
id=$(python3 integration/compiler_shards.py --bundle "$bundle" pack \
  --jar "$jar" --population full --shards 24)
printf '%s\n' "$id"
```

Distribute the bundle as a read-only internal test artifact. It contains the control JAR, dependency JARs, original plan and relative classpaths. Pass the printed ID separately to all workers and the collector. No Gradle home, fixture repository or network is needed on the workers. Each worker uses its own writable output directory. Set `shard` to a distinct integer from 0 to 23.

```sh
python3 integration/compiler_shards.py --bundle "$bundle" run \
  --id "$id" --shard "$shard" --out build/worker
```

Collect every intact `build/worker/part-*` directory under the collector's `build/census`. Preserve the directory names. An interrupted worker can rerun in a fresh directory. A missing shard, modified input, control drift or altered receipt is a failed campaign.

```sh
python3 integration/compiler_shards.py --bundle "$bundle" merge \
  --id "$id" --out build/census
```

This merge is diagnostic. Add `--gate` to enforce the threshold on the full census. A pilot bundle uses `--population pilot` at pack time. Changing the population or worker count requires a new bundle and ID.

Use the [replication audit](../compiler_oracles/replica.md) to check archived exception pairs and investigate diagnostic failures independently of the gate.

## Population and evidence

Plan schema 2 accounts for every class in the versioned DevKit payload. ASM reports the source filename, owner and method counts. The planner checks these against the JAR entries and binds each class to a unique Kotlin file by package and filename on the target. Ownership follows the source root, including files outside the plugin package. A missing class, method, candidate, duplicate instruction or ambiguous source fails planning.

`sources.tsv` covers `compiler/src/commonMain/kotlin` and each target’s `compiler/src/k…Main/kotlin`. Only these compiler-local files contribute candidates. `shared.tsv` accounts separately for `compiler/shared` and `shared`. Both tables include source files with no candidates, and the plan pins their contents. Schema 1 archives retain their original population and hashes. Use their exact checkout to rerun them and a fresh plan for new measurements.

The nine operators invert boolean returns and conditional branches, increment integer returns, or exchange arithmetic and bitwise instructions. The mutation key pairs the class, JVM signature, Kotlin file, original line, opcode, operator and occurrence on both K2 targets. Inline locations resolve through KotlinDebug SMAP.

Version-specific imports can shift a DevKit implementation to another line. When a target-specific method has just one candidate and it is an integer or boolean return, pair it by JVM instruction position in place of the line. Record both original bytecode lines. Common sources, branches and methods with multiple candidates retain the line check. Every K2 build reconciles the complete inventory before any mutation results are counted.

`methods.tsv` lists methods including those with no candidate instructions. `inventory.tsv` records every site, including unsampled locations and the initializer, synthetic/bridge, identity and data-method groups outside the body population. The pilot assigns 128 slots to packages by largest remainder. SHA-256 orders candidates within each package before running the fixture. The full census selects every eligible body site. A site counts once regardless of the number of compilations.

Each worker requires the unchanged application to agree with Full. For DSL and portable discovery it compares the corresponding ordinary Kotlin results. The runtime classpath has no Full fallback. A second unmutated compilation instruments the selected instructions and must retain identical class files, observations and REPORT trace. The fixture also consumes an unmodified binary library and a large generated annotation array.

* `killed` requires a successful compiler and JVM run on both targets, a named result change or a public diagnostic contract violation, and an exact repeat with the marker removed. The worker requires the same named observation, original response and changed response on both K2 versions before repeating it and at merge. Application witnesses also run alone against the control and the mutant in fresh JVMs.
* A wrong `supportedCoverage` qualifies only with a complete trace, matching route totals, a well-formed percentage or `n/a`, and matching REPORT operations at the exact source locations.
* `verified_exception` separately records a named application exception returned by a successful process. The isolated operation must reproduce its exact type and receiver observations. Only the explicit exception set in `evidence.py` qualifies. These rows receive no strict gate credit.
* Compile failures, application failures, report errors, timeouts, unstable results, version disagreements, survivors and unexecuted sites remain in the denominator. Unexpected application output after a successful exit records a harness error and preserves the logs. A broken control aborts the shard. Harness errors and unstable results fail merge. Ordinary bytecode, trace route or allocation differences earn no credit.

Keep `summary.json`, `results.json`, the inventory, the plan and all part directories. The per-site receipts preserve process status and log digests. Source changes require a new plan.
