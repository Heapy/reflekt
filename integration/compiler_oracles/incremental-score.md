# Incremental mutation score

Use two pinned full plans built with the same toolchain, JDK and mutation operators. Keep each original plugin JAR. Use JDK 17 and the compiler-embeddable JAR from the pinned K2 2.5.0 classpath. Supply `--asm "$asm"` if local mutation inputs are unavailable.

```bash
ims() {
  python3 integration/compiler_incremental_score.py \
    --base "$base_plan" "$base_jar" "$base_plan_id" \
    --head "$head_plan" "$head_jar" "$head_plan_id" "$@"
}
ims --out build/ims-inventory.json
ims --head-pilot "$checkout" "$archive" "$bundle_id" "$results_sha" "$summary_sha" \
    --out build/ims-pilot.json
```

Repeat `--head-pilot` for additional targeted runs. For eligible full campaigns use `--head-campaign` with the same five arguments. Pass the corresponding `--base-pilot` or `--base-campaign` evidence to check prior witnesses on unchanged methods. Use trusted verifier checkouts and independent pins for each archive. The command replays evidence using the original verdict rules. Choose a fresh output path each time.

- The denominator includes every head body site in a new or changed JVM method on either K2, plus unresolved mappings. Method identity uses owner, JVM name and descriptor. A rename counts as removal and addition. Each fingerprint excludes debug and frame data. An edit counts the entire method, including unchanged branches. Changes outside a method can affect its behavior without changing its bytecode.
- To select trials, intersect the report's `sites[].id` with fresh paired coverage before passing IDs to `--pilot-sites`. After replay, `paired_pending` lists paired sites without trials in the supplied evidence. Keep unreached sites in the denominator.
- A site earns one vote for any independently verified credit on the head plan. `lower_bound_percent` covers the supplied evidence. `score_percent` stays null for an empty comparison, ambiguous mappings or incomplete pilots. A verified full campaign counts unpaired sites as zero. Combining pilots measures the union of their inputs, which can exceed a single campaign's budget.
- `previous_witnesses` lists only structurally unchanged methods. Review any `unconfirmed_on_repeat` against the original fixture and failure reason. A shared profile name alone cannot establish a regression.

The incremental `minimum` and `target` are counts for this subset only. This report is advisory. Only a verified full campaign can establish [minimum acceptance or target attainment](../compiler_mutation/README.md#acceptance).
