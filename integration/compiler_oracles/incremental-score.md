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
- Check `changed_coverage_counts` before selecting changed positions. `disjoint` means different inputs reached the two K2s. `mixed` means repeated controls disagree and there is no other stable pair. Each site's `coverage` lists reached versions and conflicting profiles even if another input has stable coverage.
- Use `followups` to group fresh trials by profile. `pending` lists untested sites. `alternatives` lists sites already tested by other profiles without a witness. Both omit conflicting controls, previously executed pairs and detected sites. Lists can overlap across profiles. Recheck the selected IDs against fresh paired controls before running a pilot.
- A site earns one vote for any independently verified credit on the head plan. `lower_bound_percent` covers the supplied evidence. `score_percent` stays null for an empty comparison, ambiguous mappings or incomplete pilots. A verified full campaign counts unpaired sites as zero. Combining pilots measures the union of their inputs, which can exceed a single campaign's budget.
- `reruns` groups untested previous witnesses by profile and uses the head IDs even when positions move. Run fresh controls for `needs_control` and replay the report before selecting those sites. Use only `pilot_sites` with that profile’s `--pilot-sites`. Mixed controls, mixed prior observations, one-sided coverage and zero hits require separate investigation. A different profile retaining the site does not remove this check.
- For an unchanged site with no current witness, `recovery_inputs` suggests other untried profiles with stable paired hits. Finish all previous repeats first. `unconfirmed` includes failed trials, `survived` requires a clean survivor without failed repeats, and `lost_coverage` means every prior input lost its pair. Missing or contradictory controls defer suggestions. Recheck each list against its profile's fresh hit map.
- `previous_witnesses` lists structurally unchanged methods. A retained site may have lost a detector. Inspect each previous profile under `observations` even if another profile still detects the site. `observation_counts` counts site/profile pairs separately from site totals.
- `first_witnesses` lists each unchanged position with head evidence of a detection and no earlier detection in the supplied base ledgers. `first_witness_counts` separates prior survival under the same or another profile, trials without a survivor (`unconfirmed`), untried pairs (`paired_pending`) and no paired input (`not_paired`). Conflicting repeated outcomes are `mixed`. No base ledger means no comparison. A profile name may outlive its fixture. Compare sources and controls before attributing a gain. These positions never enter the incremental numerator.
- Use `coverage` on those same pairs to distinguish a missing head control (`not_measured`) from an input that ran and reached neither K2 (`no_hits`), one (`one_version`) or both (`paired`). Each entry in `hits` lists the versions reached in a single control, deduplicated across archives. Conflicting sets are `mixed`. Never combine separate one-sided controls into a pair. `coverage_counts` summarizes these states.
- `reproduced` requires the same public field or suite probe and the same digest of its ordered control and mutant values. `survived`, `unconfirmed` (including errors), conflicting repeats (`mixed`), covered but untested (`paired_pending`) and missing paired coverage in the supplied evidence (`no_paired_evidence`) stay separate. These checks award no credit.
- For a different confirmed observation (`changed`), `changed_parts` lists `control`, `mutant` or both. If the suite probe or public field changed, the list contains only `key`. Check fixture and dependency revisions even if the control stayed fixed. For example, extending [the factory input](pilot-results.md#format-51-providers-and-binary-factories) changed 17 mutant warning lists while keeping the clean control unchanged.

The incremental `minimum` and `target` are counts for this subset only. This report is advisory. Only a verified full campaign can establish [minimum acceptance or target attainment](../compiler_mutation/README.md#acceptance).
