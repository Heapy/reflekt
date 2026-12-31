# Compiler mutation progress

## Current acceptance

The [full campaign at `c01ffd46`](https://github.com/Heapy/reflekt/actions/runs/52775165481/job/163525306229) **passed the mandatory 40% minimum** with **1,953 / 4,741** (41.19%). Hosted replay of all 48 shards credited 1,254 applications and 699 public REPORT changes. The minimum was 1,897, leaving 56 kills to spare. **The 85% engineering target remains unmet** by 2,077 kills (4,030 required).

The newer `ea345321` compiler has 4,760 sites. Its [minimum and target](../integration/compiler_mutation/README.md#acceptance) require 1,904 and 4,046 kills respectively. Both await a fresh full campaign. Targeted results carry no acceptance credit.

One historical detection per campaign [changed only caught exception kinds](../integration/compiler_oracles/pilot-results.md#binary-dispatch-failures). The next run must include the stricter launcher from `37555bb1`. The published results stand. Setting one site aside as a sensitivity check still leaves `c01ffd46` 55 above minimum.

### What survived at c01ffd46

Of 2,788 uncredited sites, 2,003 have untried pairs, 337 exhausted every paired input, 63 reached only on 2.4.21, 220 only on 2.5.0 and 165 on neither. The optimistic ceiling with these inputs is **3,956 / 4,741 (83.44%)**. Even if every open site yielded a witness, at least 74 more sites would need new coverage or observations. Start with exhausted portable JVM tokens (28), metadata payloads (26) and class indexing (20). Exhaustion does not establish equivalence.

The 167 inputs reached 4,293 sites on both K2s. The four-input budget scheduled 16,015 of 266,501 pairs, skipping 4,560 after proof. All 11,455 executed trials reconcile to 4,676 survivals, 3,974 compiler errors, 592 application errors, 144 report errors, 103 version disagreements, 1,267 value changes and 699 diagnostic changes. Count distinct confirmed sites once. No blockers, missing required profiles or deferred sites.

The [merged evidence](https://github.com/Heapy/reflekt/actions/runs/52775165481/artifacts/18271533389) passed [independent local replay](../integration/compiler_oracles/campaign-history.md#reproduce) of every shard. Of 1,317 uncredited positions with a clean survival, 746 changed generated files on both K2s, 22 on one and 549 on neither. Of the 337 exhausted, 87 changed both, 10 one, 88 neither and 152 had no clean survival. These are leads only. Reopening all 203 exhaustions with an inconclusive trial would raise the optimistic ceiling to 4,159.

Compared with `33c60d07`, 3,256 positions are unchanged, 639 modified and 846 new. The latter two groups detected 383 / 1,485 (25.79%), with 272 lacking a pair. This subset is advisory. Unchanged positions kept 1,399 of 1,424 witnesses and gained 171. Of the original 1,424 input comparisons, 1,294 repeated the same public values and 60 detected a different response.

Across [all three earlier campaigns and follow-ups](../integration/compiler_oracles/incremental-score.md#check-all-earlier-detectors), 1,452 of 1,535 unchanged sites retained a previous detector and 56 had another. Of 27 gaps, seven lacked a retry, one had a partial retry, two had compiler errors and 17 survived every previous input. Those 17 involve ten Java array projections and seven nested enum defaults.

[Paired follow-ups](../integration/compiler_oracles/campaign-history.md#follow-ups-to-c01ffd46) found **306 distinct additional witnesses** on the same 4,741 positions. All 27 gaps have local reproductions, including [seven nested enums](../integration/compiler_oracles/pilot-results.md#property-annotation-defaults) and [ten Java arrays](../integration/compiler_oracles/pilot-results.md#constructor-bounds-and-inherited-java-arrays). The 306 comprise 239 sites with untried pairs, 43 exhausted sites and 24 newly paired sites. At `ea345321` [326 pairs on 305 unchanged positions](../integration/compiler_oracles/pilot-results.md#constructor-inventory-and-replacement-annotation-values) produced identical observations. One receiver check belongs to a modified method. No acceptance credit.

The [schedule preview](../integration/compiler_oracles/incremental-score.md#preview-changed-inputs-on-one-compiler) at `47ba26bb` selected all 306 leads and alternatives for 11 displaced hosted inputs. All 47 [pending trials repeated](../integration/compiler_oracles/pilot-results.md#edited-input-retries-and-blocking-evidence). Four newly paired `route-contract` positions remain outside the four-input budget. Three blocking marker failures fall outside this schedule. Slot 591 remains unconfirmed. Two inputs need the newer compiler.

The 448 unpaired positions include 244 behind version guards and 32 without direct callers. If 237 branches with throwing successors and 118 runtime checks stay uncredited, even retrying **every paired site** caps detections at **3,968**, 62 below target. The [conditional analysis](../integration/compiler_oracles/campaign-history.md#runtime-contracts-and-throwing-branches) counts overlaps once. Adding the [99 empty collection checks](../integration/compiler_oracles/campaign-history.md#empty-collection-checks) to that assumption gives 3,882. New inputs can change coverage. No equivalences established.

[Inventory changes](../integration/compiler_oracles/campaign-history.md#compiler-inventories) track method bodies across line shifts. All 4,760 positions at `ea345321` match `63d2cb69`. Recheck public responses when only the runtime changes.

Against `c01ffd46`, 4,694 sites are unchanged, 52 modified and 14 new. [Current pilots](../integration/compiler_oracles/pilot-results.md#dispatch-diagnostics-and-static-methods) tried all 57 paired changes, detecting 22. Nine reached only K2 2.5.0. [Parameter lists](../integration/compiler_oracles/pilot-results.md#constructor-visibility) caught two changes that broke invocation. Check inherited default receivers and the four new Any-method sites.

## Verified baselines

These historical campaigns used an 85% gate. All three failed it. The 41.0% run also contained a blocking harness error. Keep its verdict and the original requirements below.

| Revision | Inputs × budget | Bodies | Paired | Original 85% | Result |
| --- | --- | ---: | ---: | ---: | --- |
| [1777b518](https://github.com/Heapy/reflekt/actions/runs/52492180597) | 88 × 3 | 3,579 | 3,387 | 3,043 | 782 application + 389 REPORT = 1,171 (32.7%) |
| [646b0741](https://github.com/Heapy/reflekt/actions/runs/52541487089) | 93 × 4 | 3,793 | 3,579 | 3,225 | [Linux replay](quality-and-reliability.md#compiler-calibration) confirmed 872 application + 429 REPORT = 1,301 (34.3%) |
| [33c60d07](https://github.com/Heapy/reflekt/actions/runs/52622413753) | 121 × 4 | 4,000 | 3,773 | 3,400 | [Linux replay](quality-and-reliability.md#compiler-calibration) confirmed 1,001 application + 640 REPORT = 1,641 (41.0%) |

[Historical survivor breakdowns and ceilings](../integration/compiler_oracles/campaign-history.md#what-survived-at-33c60d07) include 48-shard replays, untried pairs, report errors, compiler failures, timeouts and version differences.

## Generic owner regressions

The [independent regression checks](../integration/compiler_oracles/regressions/README.md) reproduce a value-class mismatch at `ea345321` on both K2s, including with optional passes disabled. Full passes the unboxed argument into an inherited generic method. Both index classpaths pass the wrapper. Check `NestedValue` and `WideCounts` separately to cover the short and wide default binders. These checks carry no mutation credit.

## Member lookup regressions

[TypeLabels](../integration/compiler_oracles/regressions/README.md) checks custom runtime type annotations. Both K2s find six labels with Full, zero with the standalone index and two with the index plus Full at `b3864986` and `ea345321`. Confirm the intended scope of Kotlin type annotation lookup beyond extension function markers.

[ZoneTypes](../integration/compiler_oracles/regressions/README.md) shows different projection and nullability for an inferred Java array. Both K2s agree on the failure at `b3864986` and `ea345321`. Explicit arrays and scalar getters agree with Full.

[ThreadMembers](../integration/compiler_oracles/regressions/README.md) fails on both K2s at `b3864986` and `ea345321`. Enumerating a Thread subclass fails to link an internal JDK annotation. Full reads the inherited method name. No mutation credit.

[ExtensionOrder](../integration/compiler_oracles/regressions/README.md) reproduces a 2.4.21 ordering mismatch for ordinary and extension members at `b3864986` and `ea345321` with optimizations on and off. Both indexed classpaths agree with Full on 2.5.0. Keep it outside mutation scoring pending a fix.

## Targeted evidence

The [pilot results](../integration/compiler_oracles/pilot-results.md) record per-revision costs, remaining survivors, unsuccessful experiments and production refactoring opportunities. Each comparison uses its own pinned inventory. Only paired public observations that repeat without instrumentation count.

| Revision | Comparison | Additional witnesses on shared sites |
| --- | --- | ---: |
| b3864986 | [Constructor inventory and replacement annotation values](../integration/compiler_oracles/pilot-results.md#constructor-inventory-and-replacement-annotation-values) exposed missing constructors, duplicate type parameters and missing defaults. | 3 / 9, 1 / 17 and 6 / 6 |
| b3864986 | [Replacement defaults on nested annotation arrays](../integration/compiler_oracles/pilot-results.md#replacement-defaults-on-nested-annotation-arrays) caught stale values on a frozen client. | 6 / 10 plus one newly paired |
| b3864986 | [Cold constructors and generic type equality](../integration/compiler_oracles/pilot-results.md#cold-constructors-and-generic-type-equality) preserved the constructor check and exposed incorrect collection and bottom types. | 0 / 16 and 2 / 22 |
| b3864986 | [Static calls, serialization and changed defaults](../integration/compiler_oracles/pilot-results.md#static-calls-serialization-and-changed-defaults) exposed initialization order, missing writers, a stale default and incorrect argument binding. | 8 / 163 |
| b3864986 | [Inheritance diagnostics and enum statics](../integration/compiler_oracles/pilot-results.md#inheritance-diagnostics-and-enum-statics) caught three missing warnings and two missing static groups. | 1 / 6 and 1 / 26 |
| b3864986 | [Reopened inputs](../integration/compiler_oracles/pilot-results.md#reopened-inputs-and-provider-completeness) exposed two incomplete provider responses and one missing annotation batch. | 3 / 21 |
| b3864986 | [Static lookup and abstract receivers](../integration/compiler_oracles/pilot-results.md#static-lookup-and-abstract-receivers) exposed delayed initialization and invalid receiver acceptance. | 8 / 10 and 5 / 17 |
| b3864986 | [Private extension groups](../integration/compiler_oracles/pilot-results.md#private-extension-groups) exposed a missing property and two unexpected warnings after a separate compilation. | 2 / 17 |
| b3864986 | [Form parameters](../integration/compiler_oracles/pilot-results.md#form-parameters) exposed missing runtime type annotations and retained four hosted flag detections with a new input. | 2 / 10 |
| b3864986 | [Nested extension types](../integration/compiler_oracles/pilot-results.md#nested-extension-types) distinguished a receiver from a plain function with the same JVM interface. | 1 / 16 |
| b3864986 | [Sealed provider hierarchy](../integration/compiler_oracles/pilot-results.md#sealed-provider-hierarchy) exposed missing class information and kept seven prior detections. | 4 / 19 |
| b3864986 | [Replacement value arguments](../integration/compiler_oracles/pilot-results.md#replacement-value-arguments) distinguished zero from null while retaining three earlier detections. | 9 / 18 |
| b3864986 | [Inherited enum members](../integration/compiler_oracles/pilot-results.md#inherited-enum-members) exposed a protected method reported as internal. | 1 / 10 |
| b3864986 | [Constructor visibility](../integration/compiler_oracles/pilot-results.md#constructor-visibility) retained all 17 earlier detections and exposed a public constructor reported as protected. | 1 / 26 |
| b3864986 | [Command and method parameters](../integration/compiler_oracles/pilot-results.md#command-and-method-parameters) exposed missing parameters, a dependent generic bound, class flags, lookup warnings and visibility. | 3 / 19, 1 / 7, 3 / 11 and 2 / 13 |
| ea345321 | [Binary overloads](../integration/compiler_oracles/pilot-results.md#changes-since-the-hosted-compiler) now check whether each method remains abstract. One of the two gains overlapped the command registry. | 2 / 14 |
| b3864986 | [Generic parents and a private nested type](../integration/compiler_oracles/pilot-results.md#generic-parents-and-a-private-nested-type) exposed eight public warning changes and two application changes. | 9 / 43 and 1 / 39 |
| b3864986 | [Binary defaults and bound getters](../integration/compiler_oracles/pilot-results.md#binary-defaults-and-bound-getter-initialization) exposed six public warning changes and two missing enum initializations. | 6 / 39 and 2 / 21 |
| b3864986 | [Binary ownership](../integration/compiler_oracles/pilot-results.md#binary-ownership-and-public-warnings) exposed missing internal members. All 23 witnesses from this input repeated at ea345321. | 1 / 25 |
| b3864986 | [Companion discovery](../integration/compiler_oracles/pilot-results.md#dynamic-companion-discovery) exposed missing enum initialization at seven sites. All repeated at ea345321. | 7 / 26 |
| ea345321 | [Inherited equality](../integration/compiler_oracles/pilot-results.md#static-dispatch-and-inherited-equality) kept seven and added three on common sites plus one newly reached. None of the four counted on the older compiler. | 3 / 28 |
| b3864986 | [File initialization](../integration/compiler_oracles/pilot-results.md#static-dispatch-and-inherited-equality) exposed an unexpected operation and kept all 11 earlier detections. | 1 / 17 |
| b3864986 | [Projected varargs and Lite defaults](../integration/compiler_oracles/pilot-results.md#projected-varargs-and-lite-defaults) retained three and 17 respectively. Four further changes were at newly paired sites for these inputs. | 6 / 28 and 1 / 21 |
| b3864986 | [Private annotation access](../integration/compiler_oracles/pilot-results.md#private-annotations-and-retention) retained 14 and added four. Seven more came from input selection, including two retention checks. | 4 / 21 |
| b3864986 | [Inherited Java arrays and bounded constructors](../integration/compiler_oracles/pilot-results.md#constructor-bounds-and-inherited-java-arrays). Retained three and six respectively. All 24 repeated at ea345321. | 12 / 30 and 3 / 23 |
| b3864986 | [Typed constructor checks](../integration/compiler_oracles/pilot-results.md#typed-constructor-checks) retained two and changed eleven more on newly reached positions. All 17 repeated at ea345321. | 4 / 14 |

See [earlier pilots](../integration/compiler_oracles/campaign-history.md#targeted-evidence). These comparisons overlap and cannot be summed or applied to a full score. [Four discarded return values](../integration/compiler_oracles/pilot-results.md#unused-member-and-field-completeness) can be separated from constructor completeness in production. Keep all four sites in the denominator.

## Reproduce

Use the [pinned archives and commands](../integration/compiler_oracles/campaign-history.md#reproduce) for all four full replays, control schedules and residual evidence. Check [pilot selections](../integration/compiler_oracles/experiments.md#additional-selections-on-macos-arm64) separately.

## Next campaign

An [independent 71-pair pilot](../integration/compiler_oracles/pilot-results.md#off-schedule-signature-checks) found three changes already detected by `shelf` and one blocking output failure on an unscheduled pair. Keep the four-input signature order and review the warnings before extending the budget.

The primary agent can dispatch a full campaign from the integrated revision. Allow 180 minutes for planning. Job `163349729740` at `c01ffd46` took 116m16s with a 120-minute limit. At `47ba26bb`, the four controls on two K2s require 1,800 passes across 189 profiles, before support libraries and the suite. Check the current count before dispatch.

```bash
PYTHONPATH=integration python3 -c 'from compiler_profile_grade import REQUIRED
from compiler_profile_routes import passes
from compiler_mutation.plan import VERSIONS
print(4 * len(VERSIONS) * sum(map(passes, REQUIRED)))'
gh workflow run compiler-profiles.yml --repo Heapy/reflekt --ref master -f mode=hybrid -f limit=4
gh run list --repo Heapy/reflekt --workflow compiler-profiles.yml --limit 3 \
  --json databaseId,headSha,status,conclusion
```

Confirm the run SHA. Use Linux x64 Temurin 17, Python 3.13 and fresh `--profiles jvm suite --hybrid 4 --shards 48`. Merge all shards with `--gate`. Keep the control ID, plan ID, result and summary digests, `compiler-control` and `paired-input-evidence`. Independently replay from that SHA. Report `current_score.passed`, `target_met`, both required counts and any blockers. Use [unchanged methods](../integration/compiler_oracles/incremental-score.md) to check lost witnesses across plans.

Run the [JDK 21 annotation comparison](../integration/compiler_oracles/experiments.md#additional-selections-on-macos-arm64) as a separate pilot. Do not combine host digests or apply its gains to the JDK 17 campaign.
