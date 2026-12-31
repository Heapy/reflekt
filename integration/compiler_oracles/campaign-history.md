# Earlier compiler mutation evidence

For current acceptance and the next campaign use [compiler mutation progress](../../docs/compiler-mutation-progress.md). Earlier campaign thresholds and outcomes below remain fixed. Pilot comparisons count distinct positions only within each comparison.

## Compiler inventories

| Revision against preceding compiler | Bodies | Shared IDs | Unchanged positions | New | Modified |
| --- | ---: | ---: | ---: | ---: | ---: |
| `ea345321` index runtime | 4,760 | 4,760 | 4,760 | 0 | 0 |
| `63d2cb69` source Any dispatch and modality | 4,760 | 4,663 | 4,724 | 4 | 32 |
| `23d2d181` installed Any dispatch | 4,749 | 4,749 | 4,749 | 0 | 0 |
| `6c54511f` unbound call runtime | 4,749 | 4,749 | 4,749 | 0 | 0 |
| `ff944698` forwarding receivers | 4,749 | 4,512 | 4,719 | 10 | 20 |
| `b3864986` companion fields and copied methods | 4,741 | 4,414 | 4,670 | 40 | 31 |
| `5bb30838` inherited default runtime | 4,711 | 4,711 | 4,711 | 0 | 0 |
| `ee73e17c` abstract class receiver precedence | 4,711 | 4,556 | 4,651 | 4 | 56 |
| `d710e0de` abstract override invocation | 4,711 | 4,639 | 4,707 | 0 | 4 |
| `8ce3d55d` format 51 optional signatures | 4,709 | 4,427 | 4,483 | 54 | 172 |
| `dc21b21e` format 50 fields and defaults | 4,671 | 4,247 | 4,463 | 56 | 152 |
| `b96787c8` parent arguments and intersection bounds | 4,637 | 4,255 | 4,539 | 39 | 59 |
| `bccd7bf0` Lite markers and annotation order since `ef396648` | 4,605 | 4,534 | 4,567 | 15 | 23 |
| `e808b536` format 49 | 4,594 | 4,593 | 4,568 | 0 | 26 |
| `2a70705f` query-side overload reads | 4,593 | 4,289 | 4,517 | 27 | 49 |
| `d5010b88` generic bounds | 4,591 | 4,322 | 4,535 | 37 | 19 |
| `914d1d20` overloads after `06e338ce` | 4,567 | 4,149 | 4,369 | 143 | 55 |

The policy update preserved all 4,421 bodies from `e7a4395d`. Replaying `33c60d07` reproduced its original survivor analysis byte for byte. Across the visibility change, 4,246 IDs matched and [method comparison](incremental-score.md) identified 4,416 unchanged positions, seven new and one modified. Check previous witnesses even when lines move.

All 11 tested constructor witnesses reproduced the same public control and mutant values across both the visibility and overload changes. The visibility comparison detected four of eight changed positions. One needed a replacement library to reach it on both K2s. As a sensitivity check, extending `published-types` at `67c60180` retained 14 sites. The control changed at all 14 and the mutant value at ten. Review fixture revisions alongside [observation changes](incremental-score.md).

## Local inventories under the original 85% policy

| Revision | Inputs × budget | Bodies | Paired | Original 85% | Result |
| --- | --- | ---: | ---: | ---: | --- |
| 5b9c8415 | Local targeted pilots | 4,069 | Profile-specific | 3,459 | 3,926 IDs shared with 6b0614a5 after the three-slot dispatch change, 226 branches with a throwing successor |
| 8727f323 | Local targeted pilots | 4,069 | Profile-specific | 3,459 | Same IDs and compiler inputs as 5b9c8415. The mutation runner changed the plan digest. |
| a0a6471b | Local targeted pilots | 4,252 | Profile-specific | 3,615 | 3,272 IDs shared with 8727f323 after changes to argument binding, annotation loading and static invocation |
| 8f5f62db | Local targeted pilots | 4,260 | Profile-specific | 3,621 | 4,103 IDs shared with a0a6471b after deferring replaceable annotation factories |
| 7ea2dacc | Local targeted pilots | 4,307 | Profile-specific | 3,661 | 3,973 IDs shared with 8f5f62db after adding class annotation lookup |
| 9a8fa8d4 | Local targeted pilots | 4,314 | Profile-specific | 3,667 | 4,210 IDs shared with 7ea2dacc after deferring accessor annotation reads |
| 51dd8b77 | Local targeted pilots | 4,319 | Profile-specific | 3,672 | 3,926 IDs shared with 9a8fa8d4 after changing class annotation lookup |
| f8f88e33 | Local targeted pilots | 4,351 | Profile-specific | 3,699 | 4,036 IDs shared with 51dd8b77 after adding nested annotation readers for excluded owners |
| ae8420e3 | Local targeted pilots | 4,351 | Profile-specific | 3,699 | Same sites as f8f88e33 with a new runtime classpath for unindexed superclass traversal |
| b5862c48 | Local targeted pilots | 4,351 | Profile-specific | 3,699 | Same sites as ae8420e3 after changing runtime recovery of unindexed parent positions |
| c9e79149 | Local targeted pilots | 4,351 | Profile-specific | 3,699 | Same sites as b5862c48 with the updated runtime for foreign type substitutions |
| 67c60180 | Local targeted pilots | 4,388 | Profile-specific | 3,730 | 3,862 IDs shared with c9e79149 after adding signature header groups |

Replaying `33c60d07` against both earlier histories matched 1,613 positions. The campaign detected 1,378 with a prior input and 114 with another. All 115 missing repeats were detected in later pilots. Six repeats failed (four report errors and two compiler errors). None of the follow-ups change the campaign result.

Replayed all 48 original shards and 7,802 trials at `1777b518`. The archived observer reproduced the 3,542 eligible report checks unchanged. The observer at `801323c5` rejects the older `jvm-factories` control because its source contract has changed. Always use the matching checkout. At `646b0741` the pinned controls and routes schedule 12,957 pairs. Coverage alone caps that run at 3,579 with 101 unseen, 28 reached only on 2.4.21 and 85 only on 2.5.0.

## What survived at 33c60d07

The separate public report review validated all 708 control transcripts from 118 profiles. It reproduced 3,077 survivors, 632 diagnostic changes and 913 application changes without reclassification. The remaining 5,417 trials were outside that review.

The 48-shard replay reproduced 10,039 trials. Of 2,359 uncredited sites, 114 had no hits, 28 hit only on 2.4.21, 85 only on 2.5.0, 339 exhausted all paired inputs, one was blocked and 1,792 had unused pairs. The 94,862 remaining pairs leave a conditional ceiling of 3,434. Reopening 29 ambiguous exhaustions gives 3,463. Reopening every failure leaves 113 clean exhaustions and a ceiling of 3,660.

**The 121 inputs have a conditional ceiling of 3,357**, 43 short of the gate. Two disjoint replays exhausted the last pair on 46 sites and both remaining pairs on 60 more. Of two others, `portable-factories` exposed an empty factory list after four compiler errors at `Portable.visitCall`, and `parent-shapes` disagreed across versions. Reopening all ambiguous cases leaves 3,773 − 310 − 46 − 60. This assumes stable outcomes, including failures. Reopening even ordinary compiler and application failures gives 3,621. Neither calculation proves equivalence.

Both replays verified original hits, controls and raw trials independently. The 169 new trials included 66 survivors, 84 compiler failures (58 exit 2), 17 application failures, one disagreement and one repeated value change. The one-input group used 194 K2 launches in 680 s on macOS ARM64 BellSoft 17.0.21.1+5. The two-input group used 422 in 1,364 s on Linux x64 Temurin 17.0.21.1+2.

[Replaying 26 follow-up pilots](experiments.md#historical-controls) verified **128 distinct additions on 134 previously uncredited sites**, including 12 exhausted sites, two previously unreached sites and the blocked setter. They changed 88 application results, 39 warnings and one call count. The 128 include the factory from the residual replay once. Three sites still had application failures, one had a compiler failure and two survived. The pilots used 1,150 K2 launches in 3,494 s summed across workers. The original 41.0% is unchanged.

The [schedule review](experiments.md#check-the-four-input-schedule) with 131 measured profiles omitted every known witness at 24 of 1,769 sites with `e7a4395d` preferences. Constructor and dispatch checks reduced that to 15. The next revision restored 13 more and lost none. `FileAnalyzer.analyze` still omits `scope` and `LiteralAnalyzer.analyze` omits `creation-full` on one site each. The repaired `access-grants` observer has one mixed result.

With only each campaign's original controls, the four-input budget at `a4a51597` omitted 11, 11 and one known witness respectively. Revised preferences reduced these to **8/1,171**, **0/1,301** and **0/1,641**, displacing none. All eight are in the older `TypeAnalyzer.hasExtensionType`. These comparisons predict no score.

The total includes all 100 [cross-revision proposals](experiments.md#select-inputs-across-revisions) from `646b0741`. Twenty-six had paired coverage and 74 needed fresh controls. The 87 proposals from `1777b518` were a subset. None earned credit until it ran on this compiler.

Outcomes overlap. There were 1,163 sites with a survivor, 1,036 with compiler errors, 290 with application errors, 76 with invalid reports, 51 with version disagreements and 13 with uncredited value changes. Boolean, null and zero tests account for 685, 653 and 512 sites. The sole harness error was an empty mutable property list at `InheritedDeclaration.kt:71`. Both versions printed an incomplete `settings.access|` record.

- Of 676 paired output changes, 433 changed only generated indexes, including 66 in `CallableMetadataGenerator` and 51 in `MetadataGenerator`. Try nullable arguments, independent provider consumers and delayed annotation reads. Another 468 sites had unchanged outputs, 19 changed on one target and 1,196 had no surviving trials.
- Public calls or warnings changed at four surviving sites and 40 sites with failed applications. None of these hints earns credit. All 739 attempts at 206 reached branches with a throwing successor failed compilation. Five more had no hits.

## What survived at 646b0741

Replaying all 48 shards and 10,259 trials confirmed a **3,216 conditional ceiling**, nine below 3,225. Of 2,492 uncredited sites, 363 exhausted all paired inputs, 1,909 had unused pairs, six were blocked and 214 lacked paired coverage. Even perfect detection of all 1,915 open sites leaves 3,579 − 363. Reopening all failures leaves 138 clean exhaustions and a ceiling of 3,441. Neither bound applies to new inputs.

The four-input run left 75,817 unused pairs. Outcomes overlap across sites. There were 1,412 sites with a survivor, 927 with compiler errors, 393 with application errors, 96 with report errors and 51 with version disagreements. Boolean, null and zero tests account for 719, 716 and 533 sites. Of 881 with changed output on both K2s, 491 changed only generated indexes, including candidates for frozen provider consumers. Another 514 had unchanged outputs, 17 changed on one target and 1,080 had no surviving trials. Public calls or warnings changed at 11 surviving sites and 81 sites with failed applications. None of those hints alone earns credit.

All 16 timeouts were in the unbounded `FileInitialization.entryName` search, since bounded by `3310436e`. Both `archived-annotations` harness failures came from `AnnotationFactory.kt:23`. A missing annotation factory produced repeated warnings before the result on both K2s. Keep both trials invalid. Test replacement libraries separately.

[Replaying 63 follow-up pilots](experiments.md#historical-controls) verified **406 distinct additions on 453 previously uncredited sites**, including 19 exhaustions and one blocked site. There were 181 application changes, 16 call-count changes and 209 warning changes. Another 27 sites repeated existing credit. Of 47 uncredited sites, 30 survived, eight failed in the application, seven failed compilation and two had invalid reports. The pilots used 3,392 K2 launches in 10,188 s summed across workers. The original 34.3% is unchanged.

## What survived at 1777b518

Of 2,408 uncredited sites, 97 had no hits, 95 hit one version, 317 exhausted paired inputs, four timed out and 1,895 had untried pairs. The open sites had 73,700 unused pairs. The original ceiling of 3,070 required 1,872 of 1,899 open sites (98.6%). Reopening every failure leaves 110 clean exhaustions and a ceiling of 3,277.

### Follow-ups on the original compiler

The Linux VM reproduced the `1777b518` plan, including the JVM, adapters and all 3,579 bodies. [Replaying 73 pilots against all 48 original shards](experiments.md#historical-controls) confirmed **450 additional witnesses on 637 previously uncredited sites**. Of these, 185 changed application values, 16 public call counts, 248 public warnings and one enum diagnostic. Twenty-eight had exhausted every historical input. The other 187 include 139 with only surviving trials, 18 compiler failures, 21 application failures and nine report errors. The 4,092 K2 launches took 12,019 s summed across workers. The total counts four overlapping warnings once each and already includes the factory also found in the residual experiment. The historical score stays fixed.

The [cross-revision input selector](experiments.md#select-inputs-across-revisions) proposed 10 previously untried pairs on `646b0741` and 11 on `1777b518`. Fresh execution verified **all 21**, including six member lookup warnings and one `enums` diagnostic after `lite` survived. These results are included above. No credit moved between inventories.

### Frozen input limit

**Conditional ceiling of 3,029, fourteen short of 3,043.** Keep all 3,579 bodies. Reopen 29 ambiguous exhaustions, leaving 288. Select every uncredited, unblocked site with conclusive prior trials and exactly two unused one-pass inputs. Of 71, one gained a witness and 70 exhausted all pairs. Even perfect detection elsewhere gives 3,387 − 288 − 70. This excludes the [separate fourth-input experiment](../../docs/quality-and-reliability.md#compiler-calibration).

This assumes stable outcomes across hosts and treats compiler and application failures, including compiler crashes, as spent inputs with zero credit. All 65 new compiler failures exited with code 2 on both versions. Reopening all failures gives 3,254 (133 clean exhaustions). The limit concerns only the frozen 88 inputs. It cannot bound new fixtures, a new compiler or retries of failed launches.

The original Linux x64 Temurin and local macOS ARM64 BellSoft JDK 17 plans matched except for the Java host. All 30 fresh controls matched the archived observations and hits on both K2s. Raw replay verified 141 trials (69 survivors, 65 compiler errors, six application errors, one application change), 540 K2 launches in 4,576 s. At `ffa96d6e1b37cecb4531fe55` the `module` factory accepted an ambiguous overload and returned `code` in marked and plain runs, ending that site early. Historical credit stays fixed.

### Survivor triage

Outcomes overlap across inputs. 1,341 sites had a surviving trial, 882 compiler errors, 384 application errors, 76 report errors, 22 version disagreements, 19 uncredited value changes and four sites with 12 timeouts. No harness errors or unstable repeats. Null, boolean and zero tests account for 695, 693 and 503 uncredited sites.

| Subsystem | Uncredited | Both outputs changed on a surviving pair | Identical outputs on every surviving pair |
| --- | ---: | ---: | ---: |
| Generation | 1,084 | 443 | 172 |
| Analysis | 669 | 233 | 204 |
| Optimization | 171 | 133 | 15 |
| All subsystems | 2,408 | 856 | 477 |

Another eight sites changed generated output on one target per pair. The other 1,067 had no surviving trial. Hashes compare marked classes to controls for triage only. They neither prove equivalence nor earn credit. **Zero confirmed equivalent sites.**

The raw replay found 14 survivors with matching changes in public warnings or call totals on both versions. Thirteen affect `suite`, including two shifted source positions. One removes the `Query.kt:9:38` warning in all three stages of `java-history`. Another 74 have at least one pair with only a different breakdown by lowering, with one site in both groups. Use `report_deltas` to select new experiments. These are leads only.

Check `failed_application_reports` separately. On 155 failed pairs at 98 sites, valid compiler reports changed calls or warnings on both versions. Five other pairs had unverifiable reports. These still earn zero. The [Full-backed pilots](pilot-results.md#interface-boundaries-and-dsl-recognition) test the same behavior in applications that can complete.

Group the 856 by `paired_output` to choose a first probe. This groups identical changed artifacts and report deltas on the same both-target surviving inputs. There are 557 groups, including 117 shared by 416 sites. Other inputs and failures can differ. Always verify each site independently.

- Of 856 paired changes, 427 changed only generated index classes, 162 only file facades and 42 only generated annotations across surviving trials. These are filename groups over verified entry hashes. Try frozen provider consumers for `CallableMetadataGenerator` (63 index-only) and `SharedReferences` (45). Check annotation equality, hashes and spelling for `AnnotationObject` (26). All 47 `MemberLookupFusion` sites changed only facades.
- Of 121 report errors, 34 had conflicting trace totals and 18 malformed summaries. All 12 timeouts were in `FileInitialization.entryName`. Five paired compiler failures exhausted the Java heap in `CallableOperations.accessors` or `IndexPartitions.forEachPart`. See `failed_targets` for exit codes, phases and reasons. `blocking_trials` includes the whole ledger.
- Of 36 version disagreements, 21 paired a survivor with a compiler error (six failures on 2.4.21, 15 on 2.5.0). Five paired a survivor with an application failure on 2.5.0. Seven had different successful observations. `disagreements` preserves the direction of every pair.
- Try new input shapes for unchanged outputs. Replace a binary parent mid-build for `IncrementalLookups.record` (11), and vary the visibility of nested defaults for `AnnotationAccess.canRead` (17). Check generated provider behavior through a frozen consumer.
- For production review, 142 of 161 uncredited `CompilerSymbols` sites hit compiler errors. Of 152 branches where one successor must throw inside its method, 64 are in that file. Consider centralizing repeated symbol cardinality and signature checks in the existing linkage registry.

The [branch scan](../compiler_branch_paths.py) found 119 throwing fallthroughs and 33 throwing jump targets on both K2s. Nine had no hits. All 392 trials at the other 143 sites failed compilation. A caller could handle the exception, so keep every site open to new witnesses. Iterator tests were more productive (101 of 291 credited). Try inputs with nonempty collections before testing empty cases. The two groups contain 152 and 309 sites at `646b0741`, 161 and 316 at `0b8cc162`.

### Runtime contracts and throwing branches

The [branch replay](#reproduce) with `--gaps` adds `sensitivity` to `branches.json`. Read `frozen` with exhausted positions fixed, or `retry_all_paired` assuming every previously paired position can be retried. Both keep every body in the denominator and preserve all verified detections.

At `c01ffd46`, the 63 `AdapterContract` and 55 `InvokerContract` sites produced 390 compiler errors and 31 survivals with unchanged output. They check helper signatures and invocation interfaces. A rejection can reach `RuntimeMismatch` and fail compilation. On valid dependencies, relaxing a check can leave the generated call unchanged. Review those checks separately with incompatible synthetic dependencies. Such tests earn no mutation credit.

If these 118 positions and all 237 with a throwing continuation on either K2 remain uncredited, their union has 344 sites. Eleven overlap. Of the 344, 19 also lack paired coverage. The conditional ceiling falls from 3,956 to 3,675 with exhausted inputs fixed, or from 4,293 to 3,968 if every pair can be retried. A caller could handle the exception, or a new program could reveal a different lookup. These assumptions never change the grade.

### Empty collection checks

`sensitivity.empty_shortcuts` matches Kotlin's early exits in inlined `any`, `all` and `none`. Test the same local with `instanceof Collection`, call `isEmpty` and compare the resulting Boolean and destination with those of an exhausted iterator. Match both K2s. Keep the following `isEmpty` mutation separate. Reversing it can skip nonempty inputs.

At `c01ffd46` all 99 matching guards went uncredited. Of these, 80 have untried pairs, ten exhausted their inputs and nine lack a pair. The 319 survivals at 84 sites left emitted files unchanged. Six sites had only compiler errors (24 trials). At `33c60d07` all 81 went uncredited with 268 unchanged survivals and 24 compiler errors. A normal list still traverses its elements when the optimization is bypassed. A different iterable can fail the cast, and iteration can have side effects. These observations do not prove equivalence.

Four current guards also check runtime contracts. If all 99 remain uncredited alongside those contracts and throwing successors, the conditional ceiling is 3,599 with exhausted inputs fixed or 3,882 if every pair can be retried. Keep all sites and the original grade. Prioritize neighboring predicates and the nonempty cases when choosing inputs.

### Version-specific paths

The [version scan](../compiler_version_paths.py) checks adjacent calls to static boolean getters with opposite constant bodies. Comparing direct calls before and after resolving the guards adds recursive helpers and instance methods on final classes without inherited dispatch. In both `646b0741` and `33c60d07` this explains 74 of 113 single-version hits, up from 53. The extra 21 were `ReflectionOrder.metadataNames` (11) and `TypeAnalyzer.mentions` (10). At `1777b518` the count rose from 37 to 48. The three pinned control bundles contradicted no predictions. Static helpers without direct calls contained 16 unseen sites at `33c60d07` and 15 at each earlier revision.

At `914d1d20` the scan links 122 of 126 `OverloadHeaders` sites to the 2.4.21 guard. The original 67 direct paths miss interface callbacks. `guarded_receiver` adds 42 instance sites on `SignatureComparison` and 13 positions in helpers with no independent path. All 95 sites reached only on 2.5.0 by `freight` fall in those 122. The four unflagged `Shape` getters had no hits. The three historical scans stayed byte-identical.

The callback hint requires a nonpublic final class extending Object with every observed allocation and constructor call guarded. Constructor handles and class literals suppress the hint. At `e808b536` the scan flags 255 one-sided paths and 32 positions in static helpers without direct callers. Cross-check with `--controls` on every new campaign.

These are triage hints. External calls or reflection can reach a helper. An inlined copy is a different instruction. For production review, consider moving version-specific policy behind the existing `actual` declarations and sharing batch bounds checks outside the inline traversal if benchmarks allow. Keep all sites.

At `63d2cb69`, 245 guarded sites and 32 without direct callers overlap five of 237 branches with throwing successors. If all 509 distinct sites stayed uncredited, at most 4,251 kills would remain, 205 above the target. This conditional bound proves no equivalences. Among throwing branches outside the version scan, `CompilerSymbols` has 67 and `IndexMethods` has 56. Consider sharing signature validation while preserving lazy resolution and error messages.

## Targeted evidence

| Revision | Comparison | Additional witnesses on shared sites |
| --- | --- | ---: |
| b3864986 | [JVM static property calls](pilot-results.md#jvm-static-property-calls). Four retained. One overlap and one newly paired input. All ten repeated at ea345321. | 5 / 9 |
| b3864986 | [Overridden property annotation defaults](pilot-results.md#property-annotation-defaults). Retained nine. All 16 repeated at ea345321. | 7 / 16 |
| b3864986 | [Access flags and caller initialization](pilot-results.md#access-flags-and-caller-initialization). Both repeated at ea345321. | 2 / 27 |
| b3864986 | [Member order and context properties](pilot-results.md#member-order-and-context-properties). Seven reproduced at ea345321. All 15 other modifier detections duplicated an existing input. | 3 / 3 then 4 / 29 |
| b3864986 | [Provider results and visibility](pilot-results.md#inherited-visibility-and-provider-results) retained five and include the earlier ten menu gains. All 31 registry changes reproduced at ea345321. | 27 / 68 |
| b3864986 | Filtered annotation discovery detected four losses. One compiler error remained. | 4 / 5 |
| b3864986 | Abstract constructor modifiers. Two retained, six exception changes excluded. | 1 / 10 |
| b3864986 | [Class modifiers](pilot-results.md#class-modifiers-and-ordered-parents) with three focused slots. All ten detected in 12 trials. The four prior detections remain. | 6 / 10 |
| b3864986 | [Two annotation batches](pilot-results.md#two-annotation-batches) retained one detection and reached two new positions. One lost the full list on both reads, also at ea345321. | 0 / 16 and 1 new |
| ea345321 | [Projected keys and primitive annotations](pilot-results.md#projected-keys-and-primitive-annotations). Retained two and 14 respectively. Repeated all four additions on 6c54511f and b3864986. | 2 / 14 and 2 / 29 |
| ea345321 | [Defensive annotation reads](pilot-results.md#defensive-annotation-reads). All 24 earlier detections retained across two inputs. Repeated the three getter observations on 6c54511f and b3864986. | 1 / 44 |
| ea345321 | [Factory warnings and stale inherited properties](pilot-results.md#factory-and-member-specialization). Both reproduced on b3864986. Fourteen comparisons included nine survivors, two more application errors and one compiler error. | 2 / 14 |
| ea345321 | [Binary annotation values](pilot-results.md#binary-annotation-values-and-visibility) on nine owners. Seven retained. All seven earlier array descriptor observations also repeated. | 1 / 37 |
| ea345321 | Reified property signatures. Three retained and four more historical pairs reproduced outside the comparison. | 1 / 11 |
| ea345321 | Inherited suspend calls with four defaults. All four shared sites lost zero conversion and two further detections came from six newly reached sites. | 4 / 4 |
| ea345321 | Public fallback warnings for specific member groups. Five retained, 15 uncredited, four further changes outside the original paired set. | 7 / 27 |
| ea345321 | Reproduced 59 earlier observations (52 application and seven REPORT) and six argument conversion or initialization observations. | Repeat only |
| 63d2cb69 | An unrelated receiver successfully invoked equality on a derived interface. Eight retained, 18 uncredited. Five older observations remained intact. | 1 / 27 |
| 63d2cb69 | Object methods with guarded receivers. Two apparent additions were unexpected rejections. Eight detections retained, 16 still uncredited. | 0 / 24 |
| 6c54511f | Value-class constructor and erased invocation. Retained both earlier detections. | 6 / 36 |
| 6c54511f | Nine selected reference, annotation and diagnostic observations reproduced. Of five earlier dispatch observations, two involved unexpected rejections. | Repeat only |
| ff944698 | Inherited interface defaults and fully supplied receivers. Retained 12 and found another outside prior paired coverage. | 1 / 28 |
| b3864986 | [Application-defined Lite companion getters](pilot-results.md#historical-retests-and-lite-application-getters). Both prior compiler errors now have alternative witnesses. The product fixture reproduced public warnings for all four earlier report errors. | 3 / 10 Lite |
| b3864986 | Specialized override and inner constructor keys. Retained 15. | 4 / 29 |
| b3864986 | Companion fields and copied static annotations. Retained 16 and found 20 more outside earlier paired coverage. | 2 / 40 |
| b3864986 | Concrete Java and Kotlin parents. Retained six and recovered the lost historical witness below. | 2 / 15 |
| b3864986 | Member emission. Two supertype warnings on one additional site, two prior detections retained. | 1 / 3 |
| b3864986 | JVM method and accessor forwarding. Retained all 11 prior detections. All 44 selected witnesses reproduced from 5bb30838. | 5 / 24 |
| b3864986 | Getter and setter annotation placement. Retained 14, with one further change outside the previous paired set. | 1 / 36 |
| 5bb30838 | Abstract superclass receiver precedence in both parent orders. Retained all three erased argument detections. | 6 / 21 |
| 5bb30838 | Single and collection results with fallback. Four additional values and one new warning pair. All 19 earlier detections retained. | 5 / 32 |
| 5bb30838 | Public function discovery alongside Lite facade enumeration. Recovered the omitted file-selection witness. Four retained. Separate adapter classpath. | 4 / 17 |
| 5bb30838 | Erased positional, named and defaulted arguments. A third detection lacked an earlier pair. One compiler error. | 2 / 7 |
| ee73e17c | All 16 method annotation observations reproduced on nine unchanged sites. | Repeat only |
| d710e0de | Earlier invocation target implementation. Two survivors widened arguments. A third detection lacked an earlier pair. | 2 / 9 |
| 8ce3d55d | Generic signature registration. Three retained. All nine reproduced unchanged on 5bb30838. | 6 / 15 |
| 8ce3d55d | Binary constructor selection. Retained 18 warnings and covered the missed literal analysis case in the first scheduled profile. Both detections were known from other inputs on 33c60d07. | 2 / 21 |
| 34230828 | All 4,671 positions unchanged. The new runtime reproduced 37 selected field, default and provider observations. | Repeat only |
| dc21b21e | Field scans, enum order and typed provider selection. Separate method owners added nine. Retained 34. This expands the earlier 138-site comparison. | 38 / 146 |
| b96787c8 | Generic parents, boxed binary overloads and Unit getters. Retained 15, one further detection lacked an earlier pair. All seven prior changes reproduced on unchanged methods. | 18 / 40 |
| bccd7bf0 | Nested marker spelling and enum default order. Retained 68. All 51 previous public observations at 48 unchanged sites reproduced. | 7 / 99 |
| ef396648 | Java parent selection, array variance, missed observations and nested dependency defaults. Six added by `hub-upgrade`. Fifteen retained. | 34 / 85 |
| e808b536 | Excluded overloads after query specialization. Retained 24. Of 13 older observations, 12 reproduced and one lost its 2.4.21 hit. | 1 / 62 |
| d5010b88 | Repeated constructor calls after moving the shared type walk. Thirteen retained, four further changes newly paired. | 1 / 25 |
| 914d1d20 | Excluded binary overloads and member counts. Thirteen retained and eight further changes on newly paired sites. | 2 / 39 |
| 914d1d20 | Missing required arguments with nested type arguments. Eleven earlier constructor changes retained. | 5 / 29 |
| fccd5223 | Diagnostic choices within four inputs. Eight retained. All nine additional changes already known on 33c60d07. | 9 / 24 |
| 1271226d | Direct and erased constructor parameters. One further change had no earlier pair. | 10 / 22 |
| 8648b554 | Constructor annotation loading before invocation | 12 / 19 |
| 67c60180 | Binary replacement in nested getter types. The union with earlier groups retained 22 and added 29 on 95 shared sites. | 2 / 30 |
| 67c60180 | Named annotation value beside an empty enum array. Four earlier changes retained. | 1 / 17 |
| 67c60180 | Dynamic annotation filters, selector evaluation and portable factory flags | 6 / 18 |
| 67c60180 | First access to annotated types in bound getter signatures. Nine earlier changes retained. | 17 / 39 |
| c9e79149 | Callable flags and accessor dispatch. Three prior warning changes retained. | 2 / 16 |
| c9e79149 | Inherited array bounds. Four more changed values on newly reached sites. | 3 / 27 |
| c9e79149 | Annotation spellings on a separate BellSoft 21 plan. No additions on 17. | 15 / 21 |
| c9e79149 | Unexpected JVM parent lookups for two catalog roots | 4 / 9 |
| b5862c48 | Setter visibility after choosing shared getters | 1 / 10 |
| b5862c48 | REPORT for inherited getter calls and singleton queries | 4 / 12 |
| ae8420e3 | Public JVM lookup diagnostics after literal subtype and annotation filters | 8 / 11 |
| f8f88e33 | Excluded companions queried from a separately compiled caller | 15 / 48 |
| f8f88e33 | Cold companion lookup after adding an enum default to a parent annotation | 1 / 1 |
| f8f88e33 | REPORT on ordinary calls beside a reflection property with the same name | 3 / 9 |
| 51dd8b77 | Private sibling annotations before a companion and in its absence | 1 / 24 |
| 9a8fa8d4 | Parent annotation reads and a new interface after replacing the dependency | 5 / 27 |
| 9a8fa8d4 | Bound JVM static calls, argument reads and value-class defaults | 4 / 17 |
| 7ea2dacc | Initialization order for class, superclass, interface and companion annotations | 14 / 45 |
| 8f5f62db | New enum defaults on binary markers read through bound accessors | 3 / 21 |
| 8f5f62db | Top-level argument annotations before and after the first read of a bare parameter | 5 / 15 |
| 8f5f62db | Bound accessor reads and lazy initialization of related member annotations | 19 / 51 |
| a0a6471b | Explicit empty list of mutable properties in access observations | 2 / 20 |
| a0a6471b | Dependent defaults after the argument binding changes | 7 / 42 |
| 8727f323 | Dependent constructor and method defaults alongside file initialization | 7 / 33 |
| 5b9c8415 | Three-argument invocations after invalid receivers | 2 / 50 |
| 5b9c8415 | Revoke private access before a second omitted-argument call | 4 / 30 |
| 6b0614a5 | Stored and literal catalogs with all annotation dependencies available | 16 / 29 |
| 6b0614a5 and 5b9c8415 | Inherited recursive Java bounds isolated from other array projections | Same 11 / 21 |
| a0735fb1 | Rejection of numeric widening for boxed parameters | 10 / 25 |

From `33c60d07` to format 50, 1,471 prior witnesses map to unchanged positions. Of 63 retested, 59 reproduced exactly. The other four survived their original inputs and [changed under separate method owners](pilot-results.md#method-annotation-defaults). Of 1,408 pending, 155 have paired controls. Prioritize missing generic arguments, inherited dispatch and reruns as the compiler changes. A surviving output hash or a throwing successor alone proves neither equivalence nor unreachability.

At `5bb30838`, 74 of 78 retested `33c60d07` detections repeated exactly and three changed only the mutant value. The original `kotlin-relays` input failed at `InheritedTypes.bindings` on both K2s. [Concrete parents](pilot-results.md#concrete-type-arguments-and-supertype-warnings) recovered that site on both `5bb30838` and `b3864986`. At `5bb30838` the other 1,346 prior detections on unchanged methods still need replay.

At `b3864986` [bounded selection](pilot-results.md#bounded-selection-on-changed-methods) found 23 additional changes across 85 more positions. Avoiding the frozen hosted schedule yielded nine more in 135 fresh pairs. Alternate getter and argument descriptor checks exposed nine other positions. Across [77 pilots](pilot-results.md#factory-and-member-specialization), 91 of 354 tested positions have witnesses among 1,485 changed positions. Among unchanged methods, 103 past detections have witnesses and 33 other positions had none in the original `33c60d07` campaign. No pilot credit.

## Reproduce

From this branch, set `campaign` to `1777b518`, `646b0741`, `33c60d07` or `c01ffd46` and `archive` to the absolute path of the matching unpacked evidence. The second archive was `paired-input-evidence`, artifact `18178786811`, ZIP SHA-256 `bfe4f8199b46a0f95eec7f82150ad470df4d235d833a55eb4460a16c95e9a233`. The `33c60d07` [archive](https://github.com/Heapy/reflekt/actions/runs/52622413753/artifacts/18208454444) has ZIP SHA-256 `319dfca1800138decdf1b76d6e8c5710f2c1635a34ac47e6ecfb8d0e264ad04c`. For `c01ffd46` use artifact `18271533389` from run `52775165481`, ZIP SHA-256 `a08e4504e3fc51eb0b7f62c17c71844b7a5dcf67750dcd4c143424d99ee85927`. Reports retain IDs, locations, operators, JVM descriptors, per-input results and unused profiles.

```bash
tool="$PWD/integration/compiler_survivors.py"
residual="$PWD/integration/compiler_residual.py"
frozen=$(mktemp -d)
case "${campaign:=1777b518}" in
1777b518)
  pins=( --archive "$archive"
    --id 98c60f5a8bc54dedc61a5101629e723a25c875edbb364938aa4769dbfb5ff21b
    --plan-id ebeca34acfd7f3b06c7b90ac4bf37a3b12b105c4f188342fe064c433497d038d
    --results-sha 87ca1334f7f4b47edaa38c84ecfab8d8878147b9a1b4593b54fadf81175cf267
    --summary-sha 74fa6885eaea1d3d08e4d29a30bd88b7ead6f2bf20712fa4842a1681725046df )
  ;;
646b0741)
  pins=( --archive "$archive"
    --id b378312347b5fbbf73e1fe87f2ffc548c7bb10b8f3651d778890ea6415086d37
    --plan-id 4a5a0d279791c226979648558596494321022268abd1a51b85980db7bbc743a7
    --results-sha dedce129fbd4a3f0b96864d1a0632bc1514d79b6df37c47e3d2f2248809ad965
    --summary-sha c93a6a5b224dd01ac1a951e05f5e4db55bc5a3b4ed18430b1ae2b671f197bd6c )
  ;;
33c60d07)
  pins=( --archive "$archive"
    --id 25556ed8398257f32e635b7fbe40cdea22e38711ab32143479bf7583a6f24265
    --plan-id 67bfd27ed5178f5829a75fee1d4eb19cee6ae4b35e55c086422dcb9a55b8f129
    --results-sha 8f5d58b63035be074043e994406fa69e2fa381d77af0f961bb2518fb60f6a2fc
    --summary-sha 4c4d0876ff56e53afc462c98114f77587f620c5539c598c180a98abad6f8dd5e )
  ;;
c01ffd46)
  pins=( --archive "$archive"
    --id b45b4caf677743f9eaeab892c7b00e6d355e1a80bf16f21faf672d322ad8d8bc
    --plan-id a1326b2c5f58717d11417e07e1f53ec8c7533c9be5d9897646881da4b8a0a6a9
    --results-sha 5412a841caef46fa9a649d02c73716643ee7f484fbb567e17904af82d77f0d18
    --summary-sha 4a653044de2edda4cf3a3020883eaef0f7599d2105acd0301ca367f9ce617428 )
  ;;
*) exit 2 ;;
esac
git archive "$campaign" | tar -xf - -C "$frozen"
(cd "$frozen" && python3 -I -B "$tool" "${pins[@]}" --out "$frozen/gaps.json")
if [[ "$campaign" == 33c60d07 ]]; then
  review="$PWD/integration/recheck_compiler_profiles.py"
  (cd "$frozen" && python3 -I -B "$review" "${pins[@]}" --out "$frozen/review.json")
fi
# Set compiler to the original control bundle's compiler directory. Use local mutationInputs for ASM.
python3 integration/compiler_branch_paths.py --compiler "$compiler/compiler.jar" --plan "$compiler/plan.json" \
  --plan-id "${pins[5]}" \
  --gaps "$frozen/gaps.json" --out "$frozen/branches.json"
python3 integration/compiler_version_paths.py --compiler "$compiler/compiler.jar" --plan "$compiler/plan.json" \
  --plan-id "${pins[5]}" --controls "$(dirname "$compiler")" "${pins[3]}" --out "$frozen/versions.json"
# Run the synthetic control-flow tests with the same compiler-embeddable JAR.
asm=$(PYTHONPATH=integration python3 -c 'from compiler_branch_paths import default_asm; print(default_asm())')
javac -proc:none -cp "$asm" -d "$frozen" integration/compiler_oracles/{Branch,Version}Paths{,Test}.java
java -cp "$frozen:$asm" BranchPathsTest
java -cp "$frozen:$asm" VersionPathsTest
```

To check the `c01ffd46` control schedule independently of the trials, keep the `33c60d07` variables above. Set `bundle` to the extracted `compiler-control` artifact 18259389436 (ZIP SHA-256 `da0aebb39cc49498997e43e31bc19668cb10ff1486844a848c49741fd776d171`). Reuse the two path commands above with the head plan and bundle ID, omitting `--gaps`.

```bash
dispatch=$(mktemp -d)
git archive c01ffd46 | tar -xf - -C "$dispatch"
head_id=a1326b2c5f58717d11417e07e1f53ec8c7533c9be5d9897646881da4b8a0a6a9
control_id=b45b4caf677743f9eaeab892c7b00e6d355e1a80bf16f21faf672d322ad8d8bc
python3 integration/compiler_incremental_score.py \
  --base "$archive/current-plan.json" "$compiler/compiler.jar" "${pins[5]}" \
  --base-campaign "$frozen" "$archive" "${pins[3]}" "${pins[7]}" "${pins[9]}" \
  --head "$bundle/compiler/plan.json" "$bundle/compiler/compiler.jar" "$head_id" \
  --head-controls "$dispatch" "$bundle" "$control_id" --out "$dispatch/schedule.json"
```

For the merged comparison set `merged` to the unpacked `c01ffd46` archive. Still using the `33c60d07` pins and control variables above, run

```bash
results_sha=5412a841caef46fa9a649d02c73716643ee7f484fbb567e17904af82d77f0d18
summary_sha=4a653044de2edda4cf3a3020883eaef0f7599d2105acd0301ca367f9ce617428
python3 integration/compiler_incremental_score.py \
  --base "$archive/current-plan.json" "$compiler/compiler.jar" "${pins[5]}" \
  --base-campaign "$frozen" "$archive" "${pins[3]}" "${pins[7]}" "${pins[9]}" \
  --head "$bundle/compiler/plan.json" "$bundle/compiler/compiler.jar" "$head_id" \
  --head-campaign "$dispatch" "$merged" "$control_id" "$results_sha" "$summary_sha" \
  --suggest-pilots 2 48 --out "$dispatch/comparison.json"
```

Reuse these head variables for the [three-history review](incremental-score.md#check-all-earlier-detectors).

Use an absolute `compiler` path and JDK 17 for each residual run. At `1777b518` use `n=2`. At `33c60d07` run once for each of `n=1` and `n=2`. Check the emitted digest independently on the same host. Count the original exhaustions only once across groups with different remaining counts.

```bash
set -eo pipefail
repeat_inputs() (
  cd "$frozen" && python3 -I -B "$residual" "${pins[@]}" --compiler "$compiler" \
    --out "$frozen/residual-$n" --remaining "$n" --max-passes "$n" "$@"
)
digest=$(repeat_inputs | tee /dev/stderr | tail -n 1)
repeat_inputs --check "$digest"
```

Independent digests for the original residual archives, which include host-specific evidence

| Campaign | n | SHA-256 |
| --- | ---: | --- |
| 1777b518 | 2 | `d682b978824ee2da5f77f802d1b70460b25b047c7df7b33189005130e7ccd830` |
| 33c60d07 | 1 | `a18e36ec21c51817a545ed7c05863902028ec63392a196a35d17895d52eacc1c` |
| 33c60d07 | 2 | `0b75fd04e55868c9d7c995a0d4c27dc7dc31ebbae10ed4d626395a13c3c519ca` |

For individual inputs use the [revision-specific pilot commands](experiments.md) with the same inventory and controls on both arms.

## Follow-ups to c01ffd46

Use the [macOS selections](experiments.md#additional-selections-on-macos-arm64) from `731c26dc` on `b3864986`. The two local plan IDs differ from Linux. Check all 4,741 mappings independently on each plan with [the two-plan report](incremental-score.md). Keep `c01ffd46` as `--base-campaign` and supply each successful pilot under its trusted source snapshot as `--head-pilot`. Split by adapter classpath. Neither local report is a gate.

For this comparison take the 142 `at_slots` lines between the `b3864986` and `ff944698` headings. Leave the failed `extra18-archived-annotations` [merge and its blocker](pilot-results.md#off-schedule-signature-checks) separate. The following 15 original inputs predate changes to their source fixtures. They remain in the paired before/after experiments and are outside the current-input comparison.

```text
revisit-couriers prior-facade parent-split-lite narrow-parents abstract-was
menu-choice menu-linked factory-bare rows-bare factory-rows rows-covered
labels-unfiltered screen-prior screen-labels screen-signatures
```

All 117 ordinary pilots and nine adapter pilots replayed from raw evidence. The two reports had 120 and five `first_witnesses`, one common position. Count `base` once across reports. Of the 124 distinct changes, 91 had untried pairs, 16 had exhausted their inputs, nine reached only one K2 and eight reached neither. Eleven had two local detectors. The two sets of pilots also reproduced detections at 240 already credited sites. None establishes a new full score.

```bash
python3 - "$ordinary_report" "$adapter_report" <<'PY'
import json, sys
reports = [json.load(open(path)) for path in sys.argv[1:]]
assert all(r["categories"] == {"unchanged": 4741} for r in reports)
assert len({r["base"] for r in reports}) == 1
rows = [{item["base"] for item in r["first_witnesses"]} for r in reports]
print(len(rows[0]), len(rows[1]), len(rows[0] & rows[1]), len(rows[0] | rows[1]))
PY
```
