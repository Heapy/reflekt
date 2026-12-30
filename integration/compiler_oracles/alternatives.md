# Shard alternative compiler inputs

Run the [manual workflow](../../.github/workflows/compiler-profiles.yml) or distribute a local plan. Both modes keep every compiler body in the denominator, including bodies with no common input on the two K2 versions. Credit comes only from this run.

```sh
gh workflow run compiler-profiles.yml -f mode=pilot -f limit=3
gh workflow run compiler-profiles.yml -f mode=hybrid -f limit=3
```

The **pilot** checks whether the 40% minimum is still attainable with these inputs. It selects a site only if all its paired [profiles](README.md) together cost at most `limit` marked compiler invocations per K2 version. A two-stage program costs two. Each selected site schedules every pair and can stop only after a reproduced public difference. The upper bound includes all unresolved sites, even when the last input timed out. An impossible bound fails the job with `unreachable`. An `inconclusive` result cannot pass the compiler gate. Both modes fail on harness errors, timeouts and unstable repeats.

The **hybrid** run instead budgets up to `limit` paired profiles per reachable site and enforces the full score. Changing the compiler, the inputs or the budget requires a fresh run. Never add pilot results to the score.

## Dispatcher

Use the same checkout, Python and JDK distribution and version on every machine. To reproduce the default pilot locally, create a new bundle for 12 workers.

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
  --fresh --jar "$jar" --shards 12 --pilot 3 --profiles jvm suite)
```

`--fresh` uses no archive. To retain the [original census](../compiler_mutation/README.md), replace it with `--source "$previous" --plan-id "$plan_id" --results-sha "$results_sha" --summary-sha "$summary_sha"`. The directory must contain `plan.json`, `results.json` and `summary.json`. All three independent pins are required. Use the original dispatcher ID and SHA-256 digests of the results and summary. For a raw [replication](replica.md), replay the original revision first. A matching historical ID can only influence scheduling.

For an ungraded diagnostic, use `--max-sites 4 --profiles enums selectors` in place of `--pilot 3 --profiles jvm suite` and reduce the shard count to two. Use `--per-site N` to cap profiles per body in CLI order. Each worker needs at least one selected site.

Choose any named profile from the [table](README.md). `lite`, `lite-shadow` and `serialization` require the adapter inputs. For `js`, also run `mutationJsInputs` and provision the same Node.js version on each machine. A useful JVM set covers these scenarios.

```sh
--profiles enums foreign selectors outer-local partitions related-indexed masks outer related inherited hidden lite
```

The dispatcher pins the compiler, classpaths, fixtures, audit code, inventory and any historical inputs. Every profile runs four fresh controls per K2 version. The language, Full or Lite oracle checks expected behavior. The unmodified compiler, instrumented compiler and restored compiler must agree. Only sites visited by the **same profile on both versions** enter the queue. Inspect `observability.tsv`, `routes.json` and `budget.json` before scheduling workers. The budget counts marked and maximum additional compiler invocations, including hidden-class recompilation and JS linking.

## Current compiler gate

For a fresh assessment, replace the pilot pack command with this one.

```sh
id=$(python3 "$tool" --bundle "$bundle" pack \
  --fresh --jar "$jar" --shards 48 --hybrid 3 --profiles jvm suite)
```

`jvm` expands to every focused JVM input. The optional `suite` recompiles the original multi-probe program. `--hybrid N` chooses up to N reaching inputs per body, using the source operation and current two-version coverage. With two or more slots, the suite gets one wherever it reaches. Each body stops after the first confirmed external change. A pilot may use `--pilot-sites ID [ID ...]` or `--max-sites N`. Both prevent a passing score.

After running every worker, add `--gate` to the merge command below. It requires all focused JVM controls, every reached body scheduled, no blocking failure and `100 × killed ≥ 85 × all current bodies`. Each confirmed application response or source-checked public REPORT change earns one vote per body. The suite also reruns the named operation separately on clean and mutated classes. Exceptions, crashes, changed class files and internal traces earn no votes.

Inspect `current_score` and each row's `credit`. `possible_with_remaining_inputs` subtracts only uncovered bodies and bodies that exhausted every paired input without a witness or an unresolved trial. The bound applies only to this frozen compiler and these inputs.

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

Keep `summary.json`, `original/` (when present), `controls/`, `current-plan.json`, `routes.json`, `profile-results.json` and every shard. The merger reopens logs, recorded exit statuses and compiled artifacts. Harness failures, timeouts and unstable repeats fail verification. Compiler failures, application errors, report errors, disagreements and unchanged responses remain separate observations. Compare `paired` with `planned` to identify deferred inputs. A site may change a value in one profile and a diagnostic in another, so the two site counts can overlap.


### Compare targeted pilots

Save the bundle ID from the dispatcher, plan digest, and SHA-256 of each merged ledger and summary separately from the evidence. Use the original trusted checkout for each `--pilot-sites` arm. The compiler plan must match across all arms.

```sh
python3 -I -B integration/compiler_pilot_deltas.py --plan-id "$current_plan" \
  --before "$old_checkout" "$old_archive" "$old_bundle" "$old_results_sha" "$old_summary_sha" \
  --after "$new_checkout" "$new_archive" "$new_bundle" "$new_results_sha" "$new_summary_sha" \
  --out build/pilot-deltas.json
```

Repeat either option for overlapping pilots. The tool replays each archive in a separate process and compares credits only where both sides executed a trial. Any earlier witness prevents a new gain on the same body. Inspect `lost`, `before_only` and `after_only` before changing routes. The comparison never amends a campaign score.

To compare against all inputs of a completed campaign, replace `--before` with `--campaign` using its original checkout, archive and three pins. This requires an eligible full run with every paired site scheduled. The output covers only the sites tested in the follow-ups. Inspect `previously_untested` for newly reached sites and `availability` for their earlier coverage. A new witness on a previously credited site is a retention. Never sum results across plans.

### Read the attainable upper bound

Compare `budget.json` field `paired_sites` with `minimum` and `target` before running mutations. The first counts sites reached by at least one common profile on both compilers. The other two round 40% and 85% of **all** body sites up to integers. Only the minimum gates acceptance.

`possible_if_all_survive` counts sites with an unused common input if every scheduled trial finishes unchanged. If this count is at least `minimum`, even that worst case cannot establish an impossible bound. Choose a larger pilot if it can resolve that question, or measure the full score.

After replay, `summary.json` groups `current_score.closed_by_source` by source path. Filter `profile-results.json` by `availability` for line numbers and individual trials.

| Availability | Interpretation for the frozen inputs |
|---|---|
| `no_hits`, `one_version`, `disjoint` | Neither compiler reached the site, only one did, or their profiles never intersected. |
| `exhausted` | All common inputs ran without a qualifying change or unresolved failure. |
| `deferred`, `untried`, `blocked` | No input ran, some remain, or at least one result needs a retry. The upper bound grants each site one possible point. |
| `credited` | A qualifying witness already exists. Any unresolved trial still blocks the gate. |

`minimum_sites_needing_new_inputs` and `target_sites_needing_new_inputs` count how many unreachable or exhausted sites must gain a witness to reach 40% and 85% respectively, even if every open site succeeds. One new fixture may expose several sites. A zero shortfall does not prove a passing score. Changes to the compiler or input set require fresh controls and a full rescore.

## Recheck public reports on an earlier run

Start in a trusted, clean checkout of the original dispatch revision. Use the script and adjacent diagnostic observer from the independently reviewed revision. Keep both checkouts outside the downloaded evidence. Pin the bundle and plan IDs from dispatch, and pin the SHA-256 digests of the original `profile-results.json` and `summary.json` before any reanalysis.

```sh
python3 -I -B "$reviewed/integration/recheck_compiler_profiles.py" \
  --archive "$archive" --id "$bundle_id" --plan-id "$current_plan" \
  --results-sha "$ledger_sha" --summary-sha "$result_sha" --out "$fresh_output"
```

The original launcher replays every shard and verifies the controls, sources, result ledger and summary. The reviewed observer then compares public reports on successful JVM runs, using the original launcher's target-specific application values. A portable-binary archive must already include verified REPORT options and observations. Rebuild the controls if that proof is absent. No new score is assigned. A changed previously credited observation requires investigation and returns failure. A new difference without unmarked repeats goes into `needs_new_trials`. Use a separate `--pilot-sites` run for that profile on the identical compiler, source and classpath, keeping both archives. Never add those votes to the earlier score.

## Prioritize a small follow-up

Use the same pinned inputs and trusted original checkout as for the report recheck. Keep the two reviewed scripts and diagnostic observer together.

```sh
python3 -I -B "$reviewed/integration/compiler_followup.py" \
  --archive "$archive" --id "$bundle_id" --plan-id "$current_plan" \
  --results-sha "$ledger_sha" --summary-sha "$result_sha" --budget 80 --out "$priorities"
```

The planner replays every shard. It considers previously uncredited sites with at least one successful, unchanged run and an untried input that reached the site on both compilers. It ranks other confirmed changes in the same JVM method and then source file per additional compiler call. Ties favor coverage beyond the previous inputs. The `method` and `file` arrays give confirmed changes, attempts and additional covered sites. These are scheduling hints, not probabilities.

Each `groups` entry supplies arguments for one independent `pack` pilot on the same compiler and sources. The budget counts K2 launches, including each group's controls and dependencies, both versions, linking and all possible repeats. It excludes Gradle preparation and application runs. An ID appears in at most one group. Every original ID retains a decision, blocking failures return nonzero, and the original score remains unchanged.
