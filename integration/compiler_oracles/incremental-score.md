# Incremental mutation score

Use two pinned full plans built with the same toolchain, JDK and mutation operators. Keep each original plugin JAR. Use JDK 17 and the compiler-embeddable JAR from the pinned K2 2.5.0 classpath. Supply `--asm "$asm"` if local mutation inputs are unavailable.

```bash
ims() {
  python3 integration/compiler_incremental_score.py \
    --base "$base_plan" "$base_jar" "$base_plan_id" \
    --head "$head_plan" "$head_jar" "$head_plan_id" "$@"
}
ims --out build/ims-inventory.json
ims --base-campaign "$base_checkout" "$base_archive" "$base_id" "$base_results" "$base_summary" \
    --head-controls "$checkout" "$control_bundle" "$bundle_id" --suggest-pilots 2 48 --out build/ims-schedule.json
ims --head-pilot "$checkout" "$archive" "$bundle_id" "$results_sha" "$summary_sha" \
    --suggest-pilots 2 48 --out build/ims-pilot.json
```

Repeat `--head-pilot` for additional targeted runs. For eligible full campaigns use `--head-campaign` with the same five arguments. Pass the corresponding `--base-pilot` or `--base-campaign` evidence to check prior witnesses on unchanged methods. Use trusted verifier checkouts and independent pins for each archive. The command replays evidence using the original verdict rules. Choose a fresh output path each time.

Add `--check-head-fixtures` when combining pilots for the current inputs. After independent replay, each head pilot must match the selected sources, generated programs, frozen callers, support libraries, expected application output and public diagnostic expectations for both compiler versions in the checkout running `ims`. A deleted or superseded fixture stops the comparison before output. Retry it with current controls. This check tolerates unrelated fixture edits. It does not validate intervening changes in the Python observers or award credit. Keep historical base pilots and campaign verdicts under their original launchers.

While shards run, use `--head-controls` with the extracted `compiler-control` artifact of a fresh full hybrid dispatch. Use its `compiler/plan.json` and `compiler/compiler.jar` for the head. This replays both K2 controls, sources, routes and budget in the dispatch checkout without rebuilding the host. It contributes no trials or credit. In `schedule.missing`, `omitted` means a previous detecting input is still paired but none is scheduled. `unavailable` means none is paired. Check these rows against the completed ledger before claiming a regression. A scheduled input can be skipped after an earlier proof.

- With `--head-controls`, suggestions skip already scheduled site/input pairs. `scheduled_pairs_skipped` counts those among the otherwise untried options. Coverage, pending sites and full follow-up lists remain intact. After merge use the head campaign ledger alone to include skipped trials.
- The denominator includes every head body site in a new or changed JVM method on either K2, plus unresolved mappings. Method identity uses owner, JVM name and descriptor. A rename counts as removal and addition. Each fingerprint excludes debug and frame data. An edit counts the entire method, including unchanged branches. Changes outside a method can affect its behavior without changing its bytecode.
- To select trials, intersect the report's `sites[].id` with fresh paired coverage before passing IDs to `--pilot-sites`. After replay, `paired_pending` lists paired sites without trials in the supplied evidence. Keep unreached sites in the denominator.
- Check `changed_coverage_counts` before selecting changed positions. `disjoint` means different inputs reached the two K2s. `mixed` means repeated controls disagree and there is no other stable pair. Each site's `coverage` lists reached versions and conflicting profiles even if another input has stable coverage.
- Use `followups` to group fresh trials by profile. `pending` lists untested sites. `alternatives` lists sites already tested by other profiles without a witness. Both omit conflicting controls, previously executed pairs and detected sites. Lists can overlap across profiles. Recheck the selected IDs against fresh paired controls before running a pilot.
- Optional `--suggest-pilots PROFILES MARKED` groups at most one pair per changed position under `suggestion.pilots`. Each group supplies one profile and its `--pilot-sites` IDs. The second limit covers marked K2 passes across both versions, including multi-unit and incremental work. Budget separately for controls, support libraries and uninstrumented confirmation. Retired profiles stay in `followups` and appear under `unavailable_profiles`.
- Selection favors a profile with consistent prior credit for the same JVM method and operation, then uses hybrid input preferences. It favors distinct methods per pass, untried positions and scarce pairs. This is a deterministic heuristic. Historical evidence only guides priorities. No trial is launched, and the suggestion changes neither the score nor campaign routing.
- A site earns one vote for any independently verified credit on the head plan. `lower_bound_percent` covers the supplied evidence. `score_percent` stays null for an empty comparison, ambiguous mappings or incomplete pilots. A verified full campaign counts unpaired sites as zero. Combining pilots measures the union of their inputs, which can exceed a single campaign's budget.
- `reruns` groups untested previous witnesses by profile and uses the head IDs even when positions move. Run fresh controls for `needs_control` and replay the report before selecting those sites. Use only `pilot_sites` with that profile’s `--pilot-sites`. Mixed controls, mixed prior observations, one-sided coverage and zero hits require separate investigation. A different profile retaining the site does not remove this check.
- For an unchanged site with no current witness, `recovery_inputs` suggests other untried profiles with stable paired hits. Finish all previous repeats first. `unconfirmed` includes failed trials, `survived` requires a clean survivor without failed repeats, and `lost_coverage` means every prior input lost its pair. Missing or contradictory controls defer suggestions. Recheck each list against its profile's fresh hit map.
- `previous_witnesses` lists structurally unchanged methods. A retained site may have lost a detector. Inspect each previous profile under `observations` even if another profile still detects the site. `observation_counts` counts site/profile pairs separately from site totals.
- `first_witnesses` lists each unchanged position with head evidence of a detection and no earlier detection in the supplied base ledgers. `first_witness_counts` separates prior survival under the same or another profile, trials without a survivor (`unconfirmed`), untried pairs (`paired_pending`) and no paired input (`not_paired`). Conflicting repeated outcomes are `mixed`. No base ledger means no comparison. A profile name may outlive its fixture. Compare sources and controls before attributing a gain. These positions never enter the incremental numerator.
- Use `coverage` on those same pairs to distinguish a missing head control (`not_measured`) from an input that ran and reached neither K2 (`no_hits`), one (`one_version`) or both (`paired`). Each entry in `hits` lists the versions reached in a single control, deduplicated across archives. Conflicting sets are `mixed`. Never combine separate one-sided controls into a pair. `coverage_counts` summarizes these states.
- `reproduced` requires the same public field or suite probe and the same digest of its ordered control and mutant values. `survived`, `unconfirmed` (including errors), conflicting repeats (`mixed`), covered but untested (`paired_pending`) and missing paired coverage in the supplied evidence (`no_paired_evidence`) stay separate. These checks award no credit.
- For a different confirmed observation (`changed`), `changed_parts` lists `control`, `mutant` or both. If the suite probe or public field changed, the list contains only `key`. Check fixture and dependency revisions even if the control stayed fixed. For example, extending [the factory input](pilot-results.md#format-51-providers-and-binary-factories) changed 17 mutant warning lists while keeping the clean control unchanged.

The incremental `minimum` and `target` are counts for this subset only. This report is advisory. Only a verified full campaign can establish [minimum acceptance or target attainment](../compiler_mutation/README.md#acceptance).

## Check all earlier detectors

Start with `history_args=()` in Bash. After each [historical replay](experiments.md#historical-controls) with the full TSV, save the archive, compiler JAR and independently verified report. For a campaign without follow-ups substitute its replayed `gaps.json`. Use one report per distinct plan.

```bash
report=$work/deltas.json
history_args+=(--history "$archive" "$compiler/compiler.jar" "$report" "$(sha256sum "$report" | cut -d' ' -f1)")
```

In the current checkout use the [dispatch pins](campaign-history.md#reproduce) for a fresh full hybrid run. Add the second command after the primary agent has merged and pinned the evidence.

```bash
review=(python3 integration/compiler_witness_review.py --compare-routing "${history_args[@]}"
        --controls "$dispatch" "$bundle" "$control_id" "$head_id")
"${review[@]}" --out "$dispatch/history-schedule.json"
"${review[@]}" --results "$merged" "$results_sha" "$summary_sha" --out "$dispatch/history-results.json"
```

Each previous plan maps directly to unchanged head methods on both K2s. Each head position counts once across all prior witnesses, including targeted leads. The schedule shows which positions lack a planned detector. Only the full raw head replay supplies outcomes. `same_profile` and `different_profile` identify which input detected the position. Use the two-plan comparison above to compare actual public values. For positions without a witness, retry `untried` inputs in `not_retried` and `partial_repeat` first. `survived` requires every prior input to survive cleanly. `unconfirmed` retains failed or inconclusive outcomes. Neither report grades a campaign.

Use `--compare-routing` before revising priorities. The current planner sees the frozen ordered profiles, paired coverage and budget. `routing.changed` separates reordered inputs from replacements. `restored` and `displaced` list transitions between no planned historical detector and at least one. With results, `head_displaced` also checks every credited head input, including changed methods. Inspect these positions before adopting a change. Fixture edits or newly introduced inputs require fresh controls.

### Preview changed inputs on one compiler

Before a fresh dispatch, [preview the schedule](../compiler_pilot_schedule.py) on a pinned full JVM hybrid campaign. Repeat `--pilot` for current fixtures, with a separate trusted checkout and independent pins for each replay. All plans must match except for host execution details and classpaths. Host and adapter differences can affect coverage.

```bash
python3 integration/compiler_pilot_schedule.py \
  --campaign "$base_checkout" "$base_archive" "$base_id" "$base_plan_id" "$base_results" "$base_summary" \
  --pilot "$checkout" "$archive" "$bundle_id" "$head_plan_id" "$results_sha" "$summary_sha" \
  --out build/pilot-schedule.json
```

Each pilot replaces both K2 coverage maps for its input. Conflicting maps fail the preview. The current planner uses the original budget before inspecting results. No pilot earns acceptance credit.

- Inspect `missing` and `stale_frozen` for current inputs without current controls. `pending_repeats` lists historical detections on edited fixtures without a new trial.
- `at_risk` lists unselected or unconfirmed prior detectors and independently observed alternatives still selected. Repeated trials with different statuses or public values go to `conflicts`.
- Check `pilot_leads` for new sites with no selected witness. A scheduled input can still be skipped after an earlier detection.
- Use `candidates` to batch scheduled trials on sites without a known detection. Each profile groups new coverage (`new_pair`), previously paired inputs without a trial (`first_trial`) and refreshed edits with a recorded outcome (`edited_retry`). Inspect `previous` before retrying compiler or application errors. Stale controls and attempted current pairs are omitted. Counts overlap `reopened` and give no score.
- Use `reopened` to target previously exhausted or unpaired sites. Each row lists refreshed inputs with new paired coverage or edited fixtures that still reach the site. The preview omits already attempted pairs and sites with a confirmed witness. Check `scheduled` before assuming the next campaign will try an input.
- `pilot_outcomes` counts every supplied trial, including repeats. Inspect `blocking_trials` even for unscheduled pairs. Each entry points into `evidence` by index (0 is the full campaign) and preserves the original verdict and per-version failures. The preview gives no pass or fail verdict.

### Track pilot detections across hosts

For a historical campaign with a separate pilot plan, supply its replayed `gaps.json` in `--history`. Generate one incremental comparison per local plan using just the frozen `--base-campaign` and its independently verified `--head-pilot` runs. Preserve each comparison’s SHA-256. Append these arguments before building `review` above.

```bash
history_args+=(--pilot-leads "$ordinary_report" "$ordinary_sha"
              --pilot-leads "$adapter_report" "$adapter_sha")
```

The comparison must match the campaign, ledger and summary pins, full unchanged inventory, earlier witnesses and original trials. `pilot_leads` groups `first_witnesses` by original position and lists each report and detecting input. Repeated inputs count once. Inspect `mixed` separately. These leads only extend the list of prior detectors to recheck. The new head must still match each method on both K2s, and only its merged results can confirm a detection. Run without `--pilot-leads` to reproduce the original review.
