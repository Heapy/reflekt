# Shard alternative compiler inputs

Use this audit to try multiple [profiles](README.md) on the current DevKit compiler. It preserves the [original census](../compiler_mutation/README.md). The default mode records observations. An explicit hybrid plan measures the current compiler separately. Every body instruction in the current inventory gets a row, including those absent from the previous revision. A matching historical ID only influences pilot priority.

## Dispatcher

Use the same checkout, Python and JDK distribution and version on every machine. Put the original full campaign's `plan.json`, `results.json` and `summary.json` in `$previous`. Pin `$plan_id` to the trusted dispatcher's plan ID and `$results_sha` and `$summary_sha` to the independently recorded SHA-256 hashes of `results.json` and `summary.json`. These pins allow a new revision to reuse an archived population. To independently validate historical behavior against its raw worker logs, run the [replication](replica.md) on its own revision first.

```sh
./gradlew :reflekt-compiler:k250Jar \
  :reflekt-core:publishAllPublicationsToFixtureRepository \
  :reflekt-runtime:publishAllPublicationsToFixtureRepository \
  :reflekt-dsl:publishAllPublicationsToFixtureRepository \
  :reflekt-lite:publishAllPublicationsToFixtureRepository
./gradlew -p integration/compiler_mutation mutationInputs mutationAdapters
version=$(sed -n 's/^version=//p' gradle.properties)
jar="compiler/build/libs/reflekt-compiler-k250-$version.jar"
tool=integration/compiler_profile_shards.py
bundle=build/profile-control
id=$(python3 "$tool" --bundle "$bundle" pack \
  --source "$previous" --plan-id "$plan_id" --results-sha "$results_sha" --summary-sha "$summary_sha" \
  --jar "$jar" --shards 2 --max-sites 4 --profiles enums selectors)
```

The example is a two-worker pilot. Omit `--max-sites` to schedule every paired ID. By default all paired profiles for each scheduled ID run, including historical successes. `--per-site N` limits a pilot to the first N available inputs in CLI order. New IDs and previously uncovered sites have first priority, followed by survivors and compiler failures. The dispatcher balances workers by expected compiler invocations. Each worker must receive at least one ID.

Choose any named profile from the [table](README.md). `lite`, `lite-shadow` and `serialization` require the adapter inputs. For `js`, also run `mutationJsInputs` and provision the same Node.js version on each machine. A useful JVM set covers these scenarios.

```sh
--profiles enums foreign selectors outer-local partitions related-indexed masks outer related inherited hidden lite
```

The dispatcher pins the compiler, classpaths, fixtures, audit code, complete inventory and historical inputs. Every profile runs four fresh controls per K2 version. The language, Full or Lite oracle checks expected behavior. The unmodified compiler, instrumented compiler and restored compiler must agree. Only sites visited by the **same profile on both versions** enter the queue. Inspect `observability.tsv`, `routes.json` and `budget.json` before scheduling workers. The budget counts marked and maximum additional compiler invocations, including hidden-class recompilation and JS linking.

## Current compiler gate

For a fresh assessment, replace the pilot pack command with this one.

```sh
id=$(python3 "$tool" --bundle "$bundle" pack \
  --source "$previous" --plan-id "$plan_id" --results-sha "$results_sha" --summary-sha "$summary_sha" \
  --jar "$jar" --shards 48 --hybrid 2 --profiles jvm suite)
```

`jvm` expands to every focused JVM input. The optional `suite` recompiles the original multi-probe program. `--hybrid N` chooses up to N reaching inputs per body, using the source operation and current two-version coverage. At N=2 one slot goes to the suite wherever it reaches. Each body stops after the first confirmed external change. A pilot may use `--pilot-sites ID [ID ...]` or `--max-sites N`. Both prevent a passing score.

After running every worker, add `--gate` to the merge command below. It requires all focused JVM controls, every reached body scheduled, no blocking failure and `100 × killed ≥ 85 × all current bodies`. Each confirmed application response or source-checked public REPORT change earns one vote per body. The suite also reruns the named operation separately on clean and mutated classes. Exceptions, crashes, changed class files and internal traces earn no votes.

Inspect `current_score` and each row's `credit`. Unreached bodies and exhausted negative trials remain in the denominator. `possible_with_remaining_inputs` assumes that every uncredited body with any untried input could still be detected. It applies only to this frozen compiler, controls and observed results.

## Workers and replay

Distribute the complete read-only bundle and the trusted `id` separately. Use one job per zero-based `shard` and an empty output directory per job.

```sh
python3 -u "$tool" --bundle "$bundle" run --id "$id" --shard "$shard" --out build/worker
```

Collect every `part-*` directory under the same root. Merge on the same checkout using the original control bundle.

```sh
python3 "$tool" --bundle "$bundle" merge --id "$id" --out build/alternatives
```

The worker reuses each mutant JAR across its profiles. Each compilation and each application runs in a fresh process. Only identical changes on both versions require new uninstrumented compilations. Repeated outputs, generated bytes, caller identity, hit markers and public diagnostics are checked against the control contract.

Keep `summary.json`, `original/`, `controls/`, `current-plan.json`, `routes.json`, `profile-results.json` and every shard. The merger reopens logs, recorded exit statuses and compiled artifacts. Harness failures, timeouts and unstable repeats fail verification. Compiler failures, application errors, report errors, disagreements and unchanged responses remain separate observations. Compare `paired` with `planned` to identify deferred inputs. A site may change a value in one profile and a diagnostic in another, so the two site counts can overlap.
