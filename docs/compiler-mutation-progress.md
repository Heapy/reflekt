# Compiler mutation progress

## Verified baselines

| Revision | Inputs × budget | Bodies | Paired | Required | Result |
| --- | --- | ---: | ---: | ---: | --- |
| [1777b518](https://github.com/Heapy/reflekt/actions/runs/52492180597) | 88 × 3 | 3,579 | 3,387 | 3,043 | 782 application + 389 REPORT = 1,171 (32.7%) |
| [646b0741](https://github.com/Heapy/reflekt/actions/runs/52541487089) | 93 × 4 | 3,793 | 3,579 | 3,225 | [Linux replay](quality-and-reliability.md#compiler-calibration) confirmed 872 application + 429 REPORT = 1,301 (34.3%) |
| 801323c5 through bfa9f160 | Local targeted pilots | 3,822 | Profile-specific | 3,249 | Identical compiler plan, no full score |
| dd535102 | Local targeted pilots | 3,823 | Profile-specific | 3,250 | 3,643 IDs shared with the preceding local plan |
| 0b8cc162 | Local targeted pilots | 3,930 | Profile-specific | 3,341 | 3,406 IDs shared with dd535102 |
| 7ffb8acf | Local targeted pilots | 3,932 | Profile-specific | 3,343 | 3,705 IDs shared with 0b8cc162 |
| 2ac754f6 | Local targeted pilots | 3,939 | Profile-specific | 3,349 | 3,802 IDs shared with 7ffb8acf |
| 187eae02 | Local targeted pilots | 4,000 | Profile-specific | 3,400 | 3,535 IDs shared with 2ac754f6 |
| 1455d328 | Local targeted pilots | 4,000 | Profile-specific | 3,400 | Same sites as 187eae02, new runtime classpath |
| b7e63873 | Local targeted pilots | 4,000 | Profile-specific | 3,400 | Same sites as 1455d328, new runtime classpath |
| a4d743e3 | Local targeted pilots | 4,000 | Profile-specific | 3,400 | Same sites as b7e63873, new runtime classpath |
| ca8c9627 | Local targeted pilots | 4,000 | Profile-specific | 3,400 | Same sites as a4d743e3, new runtime classpath |
| 860f6e3c | Local targeted pilots | 4,000 | Profile-specific | 3,400 | Same sites as ca8c9627, new runtime classpath |
| a0735fb1 | Local targeted pilots | 4,054 | Profile-specific | 3,446 | 3,828 IDs shared with 860f6e3c after the PairInvoker checks |
| 6b0614a5 | Local targeted pilots | 4,062 | Profile-specific | 3,453 | 3,411 IDs shared with a0735fb1, 226 branches with a throwing successor |
| 5b9c8415 | Local targeted pilots | 4,069 | Profile-specific | 3,459 | 3,926 IDs shared with 6b0614a5 after the three-slot dispatch change, 226 branches with a throwing successor |

Replayed all 48 original shards and 7,802 trials at `1777b518`. The archived observer reproduced the 3,542 eligible report checks unchanged. The observer at `801323c5` rejects the older `jvm-factories` control because its source contract has changed. Always use the matching checkout. At `646b0741` the pinned controls and routes schedule 12,957 pairs. Coverage alone caps that run at 3,579 with 101 unseen, 28 reached only on 2.4.21 and 85 only on 2.5.0.

## What survived at 646b0741

Replaying all 48 shards and 10,259 trials confirmed a **3,216 conditional ceiling**, nine below 3,225. Of 2,492 uncredited sites, 363 exhausted all paired inputs, 1,909 had unused pairs, six were blocked and 214 lacked paired coverage. Even perfect detection of all 1,915 open sites leaves 3,579 − 363. Reopening all failures leaves 138 clean exhaustions and a ceiling of 3,441. Neither bound applies to new inputs.

The four-input run left 75,817 unused pairs. Outcomes overlap across sites. There were 1,412 sites with a survivor, 927 with compiler errors, 393 with application errors, 96 with report errors and 51 with version disagreements. Boolean, null and zero tests account for 719, 716 and 533 sites. Of 881 with changed output on both K2s, 491 changed only generated indexes, including candidates for frozen provider consumers. Another 514 had unchanged outputs, 17 changed on one target and 1,080 had no surviving trials. Public calls or warnings changed at 11 surviving sites and 81 sites with failed applications. None of those hints alone earns credit.

All 16 timeouts were in the unbounded `FileInitialization.entryName` search, since bounded by `3310436e`. Both `archived-annotations` harness failures came from `AnnotationFactory.kt:23`. A missing annotation factory produced repeated warnings before the result on both K2s. Keep both trials invalid. Test replacement libraries separately.

[Replaying 59 follow-up pilots](../integration/compiler_oracles/experiments.md#historical-controls) verified **379 distinct additions on 428 previously uncredited sites**, including 19 exhaustions and one blocked site. There were 154 application changes, 16 call-count changes and 209 warning changes. Another 26 sites repeated existing credit. Of 49 uncredited sites, 32 survived, eight failed in the application, seven failed compilation and two had invalid reports. The pilots used 3,212 K2 launches in 9,598 s summed across workers. The original 34.3% is unchanged.

## What survived at 1777b518

Of 2,408 uncredited sites, 97 had no hits, 95 hit one version, 317 exhausted paired inputs, four timed out and 1,895 had untried pairs. The open sites had 73,700 unused pairs. The original ceiling of 3,070 required 1,872 of 1,899 open sites (98.6%). Reopening every failure leaves 110 clean exhaustions and a ceiling of 3,277.

### Follow-ups on the original compiler

The Linux VM reproduced the `1777b518` plan, including the JVM, adapters and all 3,579 bodies. [Replaying 70 pilots against all 48 original shards](../integration/compiler_oracles/experiments.md#historical-controls) confirmed **434 additional witnesses on 627 previously uncredited sites**. Of these, 169 changed application values, 16 public call counts, 248 public warnings and one enum diagnostic. Twenty-eight had exhausted every historical input. The other 193 include 145 with only surviving trials, 18 compiler failures, 21 application failures and nine report errors. The 3,974 K2 launches took 11,641 s summed across workers. The total counts four overlapping warnings once each and already includes the factory also found in the residual experiment. The historical score stays fixed.

The [cross-revision input selector](../integration/compiler_oracles/experiments.md#select-inputs-across-revisions) proposed 10 previously untried pairs on `646b0741` and 11 on `1777b518`. Fresh execution verified **all 21**, including six member lookup warnings and one `enums` diagnostic after `lite` survived. These results are included above. No credit moved between inventories.

### Frozen input limit

**Conditional ceiling of 3,029, fourteen short of 3,043.** Keep all 3,579 bodies. Reopen 29 ambiguous exhaustions, leaving 288. Select every uncredited, unblocked site with conclusive prior trials and exactly two unused one-pass inputs. Of 71, one gained a witness and 70 exhausted all pairs. Even perfect detection elsewhere gives 3,387 − 288 − 70. This excludes the [separate fourth-input experiment](quality-and-reliability.md#compiler-calibration).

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

Check `failed_application_reports` separately. On 155 failed pairs at 98 sites, valid compiler reports changed calls or warnings on both versions. Five other pairs had unverifiable reports. These still earn zero. The [Full-backed pilots](#interface-boundaries-and-dsl-recognition) test the same behavior in applications that can complete.

Group the 856 by `paired_output` to choose a first probe. This groups identical changed artifacts and report deltas on the same both-target surviving inputs. There are 557 groups, including 117 shared by 416 sites. Other inputs and failures can differ. Always verify each site independently.

- Of 856 paired changes, 427 changed only generated index classes, 162 only file facades and 42 only generated annotations across surviving trials. These are filename groups over verified entry hashes. Try frozen provider consumers for `CallableMetadataGenerator` (63 index-only) and `SharedReferences` (45). Check annotation equality, hashes and spelling for `AnnotationObject` (26). All 47 `MemberLookupFusion` sites changed only facades.
- Of 121 report errors, 34 had conflicting trace totals and 18 malformed summaries. All 12 timeouts were in `FileInitialization.entryName`. Five paired compiler failures exhausted the Java heap in `CallableOperations.accessors` or `IndexPartitions.forEachPart`. See `failed_targets` for exit codes, phases and reasons. `blocking_trials` includes the whole ledger.
- Of 36 version disagreements, 21 paired a survivor with a compiler error (six failures on 2.4.21, 15 on 2.5.0). Five paired a survivor with an application failure on 2.5.0. Seven had different successful observations. `disagreements` preserves the direction of every pair.
- Try new input shapes for unchanged outputs. Replace a binary parent mid-build for `IncrementalLookups.record` (11), and vary the visibility of nested defaults for `AnnotationAccess.canRead` (17). Check generated provider behavior through a frozen consumer.
- For production review, 142 of 161 uncredited `CompilerSymbols` sites hit compiler errors. Of 152 branches where one successor must throw inside its method, 64 are in that file. Consider centralizing repeated symbol cardinality and signature checks in the existing linkage registry.

The [branch scan](../integration/compiler_branch_paths.py) found 119 throwing fallthroughs and 33 throwing jump targets on both K2s. Nine had no hits. All 392 trials at the other 143 sites failed compilation. A caller could handle the exception, so keep every site open to new witnesses. Iterator tests were more productive (101 of 291 credited). Try inputs with nonempty collections before testing empty cases. The two groups contain 152 and 309 sites at `646b0741`, 161 and 316 at `0b8cc162`.

### Version-specific paths

The [version scan](../integration/compiler_version_paths.py) checks adjacent calls to static boolean getters with opposite constant bodies. At `646b0741`, 20 sites on 2.4.21 and nine on 2.5.0 lie behind closed branches. Another 24 on 2.4.21 have only guarded direct callers. Together they account for 53 of the 113 single-version sites. Fifteen of 101 unseen sites are in the inline `MetadataBatches` templates with no direct call in either payload. The respective totals were 37 and 15 at `1777b518`. Both control bundles had zero contradictory hits. At `ca8c9627` the scan found 53 and 16, including `Discovery.reportRuntimeMismatch`.

These are triage hints. External calls or reflection can reach a helper. An inlined copy is a different instruction. For production review, consider moving version-specific policy behind the existing `actual` declarations and sharing batch bounds checks outside the inline traversal if benchmarks allow. Keep all sites.

## Targeted evidence

JDK 17, K2 2.4.21 and 2.5.0. Each arm ran Full, clean, coverage and restored controls. Every credited result matched without instrumentation and survived raw merge. Use the [paired pilot comparison](../integration/compiler_oracles/alternatives.md#compare-targeted-pilots) to deduplicate. Times include control setup and concurrent builds.

| Family | Previous input | New input | New witnesses | K2 launches before / after | Seconds before / after |
| --- | --- | --- | ---: | ---: | ---: |
| Inherited operator and infix flags | slots, 6 survivors + 1 application error | intersections, 1 application error | 6 | 22 / 34 | 154 / 248 |
| Declared function flags | slots, 5 survivors + 1 application error | actions, no survivors | 6 | 20 / 32 | 153 / 235 |
| Standard single lookup | selectors, 8 survivors | exact-lookup, 1 survivor | 7 | 24 / 40 | 161 / 266 |
| Remaining selector survivors | selectors, 27 survivors | exact-lookup, no survivors | 27 | 62 / 118 | 431 / 879 |

A separate read-only `member-contract` pilot recovered the one remaining inherited site in 12 K2 launches (97 s). Both invocation probes failed at `243aec1fa5c9429c1e38344b`. Reading signatures independently revealed protected visibility on public methods, including `equals` and `hashCode`. Only the successful signature comparison counts.

**47 distinct witnesses across 48 selected sites** relative to the named comparators on plan `602504d668161b1b1b69c865b9e2f71b190fc914c212d0559330bde78613f493`. Of 13 application changes, five lose inherited flags, one adds both flags to the unrelated scale method, five change declared flags and two shift visibility. No historical credit changes. Other profiles might overlap.

The primary agent's `exact-lookup` fixture exposed 34 mutations outside its original 11-site pilot. Eleven affected `isSingle`, seven `analyze` and 16 `named`. All added fallback warnings at lines 16–18 with unchanged application values. The remaining `38e559b58e6bc453adbe922e` inverts the arity check at `MemberLookupFusion.kt:25`. Both predicates left class hashes unchanged. A third input, `related`, uses `constructors.single()` without a predicate. Class hashes changed on both targets but results and public diagnostics survived (10 launches, 62 s). Equivalence remains unresolved.

On both compilers, `intersections` and `exact-lookup` matched Full with all six passes enabled and disabled. STRICT rejected exactly the five REPORT sites per profile and configuration. These control checks earn no credit.

### Refreshed inventory

On plan `f7c9cfbccdf53e694df2c20f9a467ba656068618bc9ed2cc34811aca4c76e0fa`, count a site once relative to its comparison input. Keep results separate from the 3,822-body plan.

| Family | Previous input | New input | New witnesses | K2 launches before / after | Seconds before / after |
| --- | --- | --- | ---: | ---: | ---: |
| Collection mutability | hierarchy, 8 survivors | collection-views, no survivors | 8 | 24 / 40 | 276 / 683 |
| Property, getter and setter | accessors, 5 survivors + 2 application errors + 1 compiler error | access-grants, no survivors | 8 | 24 / 40 | 175 / 664 |
| Same file, adjacent source and binary | derivations, 6 survivors + 4 REPORT changes | origin-queries, no survivors | 6 | 40 / 52 | 451 / 474 |
| Ordinary Java property | migration, 1 survivor | owned, no survivors | 1 | 12 / 14 | 91 / 100 |
| Generated registry | member-contract, 2 survivors + 7 application errors | route-registry, 7 survivors | 2 | 26 / 32 | 208 / 257 |
| Kotlin rename behind Java | java-history, 1 survivor | java-history with phase warnings | 1 | 42 / 50 | 178 / 232 |
| Child without parent provider | accessors, 15 survivors | detached-rows, no survivors | 15 | 38 / 70 | 299 / 490 |
| Annotation equality, hash and spelling | array-roles and class-queries, 10 survivors | annotation-keys, 1 survivor | 9 | 38 / 46 | 254 / 316 |
| Annotation tables and constructors | array-roles, 5 application errors | class-queries, 5 new warnings on annotations | 5 | 18 / 30 | 71 / 130 |
| Parent and local access checks | accessors, parent-shapes and actions, 31 survivors + 1 compiler error | detached-rows, 15 survivors + 2 compiler errors | 15 | 90 / 104 | 471 / 608 |

**70 distinct additions across 110 sites** including 27 application changes and 43 REPORT changes. All eight collection mutations collapsed distinct Kotlin types despite unchanged JVM classifiers. One reduced 16 distinct types to nine. Grant and revoke transitions caught seven access mutations (38 launches, 299 s). Reading visibility exposed the eighth, which changed public properties and getters to protected.

The public report scan led to ten source-origin candidates. Five added an unwarranted warning for a neighboring source and one for the property read itself. Four others were already detectable with `derivations`. Full and both unmodified compilers agreed with the six passes on and off. REPORT and STRICT matched at four collection, nine access and two origin sites per configuration.

The original `owned` lacked coverage for the Java case. Reading `InvocationTargetException.cause` as ordinary data exposed a spurious unsupported warning and raised the public total from one to two. With optimizations on and off, clean STRICT emitted identical classes to REPORT with no warnings on both versions.

Two `emitMembers` mutations removed all six declared methods while preserving six properties. A frozen DSL reader exposed the partial tables without requiring a complete callable index. Seven changes to method and property coverage still passed the registry's declaration filters.

The incremental application and invalidation checks passed with and without the mutation. Comparing public reports by phase exposed the missing `memberFunctions` warning on the initial build, query refresh and clean rebuild. The ancestor edit remained warning-free. Count both K2 iterations in the edit process.

One shared output group pointed to 15 access checks. Each mutant added warnings for ordinary generic functions and properties. Two also lost a required getter warning. Full and clean values agreed, with five expected REPORT and STRICT sites in both optimization modes.

The first annotation probe caught seven and failed twice (42 launches, 244 s). Using class arrays for every member exposed both failures as successful runs with wrong spelling. The nine changes include five spelling, three hash and one equality defects. Both modes agreed on one warning. Full and Reflekt controls passed on JDK 17 and when replayed on JDK 21. On JDK 17, 11 additional spelling candidates survived both inputs (30 / 30 launches, 134 / 160 s). On [JDK 21](../integration/compiler_oracles/experiments.md#additional-selections-on-macos-arm64), all 12 survived `array-roles` (32 launches, 220 s). `annotation-keys` confirmed the nested-name change at `0521eacd3d2522b04aedbb02` and 11 survived (34 launches, 243 s). Keep that gain on its separate JVM plan.

### Interface boundaries and DSL recognition

On plan `9bab4541b95b80cb16f7eb65cd340d16e0780bac1e1cc86d3f82e7c198a15615`, **44 distinct additions on 59 matched sites**. All 44 changed public diagnostics. Seven more were already detectable, eight remain uncredited and two dispatch sites had no matching trial.

Twenty sites survived `scope` and the remaining site survived `java-owners` (58 K2 launches, 368 s). `replacement` already caught seven of the 20 (126 launches, 584 s). `marker-edges` caught 18 of 21 through REPORT (88 launches, 506 s), adding 11. Three zero tests at `IndexScope.kt:95,99` still survived.

The superclass supplies private metadata. Empty interfaces and private helpers must preserve the safe member lists. Public members and an inherited marker require three warnings. REPORT and STRICT agreed with optimizations on and off on both K2s.

All 12 recognition candidates failed in `dispatch` (32 launches, 158 s). The DSL program caught seven signature checks and two owner checks through reduced public call counts, with one compiler error (54 launches, 319 s). Both optimization modes agreed on the two warnings for named and resolver-based creation.

All 13 `links` and nine `scope` applications failed at lowering and specialization sites (62 launches, 365 s). Full fallback let `migration` catch four lost call totals and `compatibility` expose 16 changed warnings (110 launches, 619 s). Two `resolve` trials still failed compilation or report validation. The two DSL owner changes also produced invalid reports in `migration`. Only the independent successful DSL applications count.

At six supertype traversal sites, `links` failed four applications and left two survivors (22 launches, 84 s). `compatibility` exposed four warning changes and left two survivors (32 launches, 117 s). Prefer it for typed supertypes, branches and rows. The historical replay independently caught five changes on 13 row sites, including two incorrect supertype lists.

### Linux replay on dd535102

Temurin 17.0.21.1+2 produced the same 3,823 bodies, compiler, sources and classpaths as the Mac. Only the recorded Java host changed. Keep Linux plan `a3ace819209c37e0ff7a92cf6260747734ca64bb41b74201ee9ab8534b0c870e` separate.

On excluded classes, 14 trials survived `related`, `class-queries` or `bindings`. Two applications and one compiler failed (62 K2 launches, 182 s). `unindexed-members` added **nine REPORT witnesses on 17 sites** (62 launches, 169 s). Eight incorrectly warned on public properties and one on overloaded constructors. Two also dropped a necessary warning. Both modes agreed on the delegate and restricted setter. Five survived, two failed compilation and one application failed.

Five object-receiver mutations survived `reified` (20 launches, 56 s). Each let an invalid receiver trigger default evaluation and publish a value. `static-receiver` exposed both events (28 launches, 72 s), then also checked the returned value and public reports (28 launches, 78 s). Four REPORT and STRICT sites agreed per mode. Count these five once, for **14 distinct Linux additions on 22 sites**.

All 19 selected `AnnotationAccess.canRead` sites failed compilation with `foreign-defaults` (50 launches, 122 s). Moving the token inside a private container let `nested-defaults` expose **16 warning changes** (82 launches, 239 s). Three still failed to compile. All 16 lost a required warning and three also warned on a safe lookup. Both optimization modes agreed on two warnings. Indexing the original library instead caught four overlapping sites with 12 survivors and three compiler errors (58 launches, 170 s). That variant adds no distinct witness.

The extended Linux comparison added three receiver witnesses on four sites (22 launches, 43 s) after three `reified` survivors (16 launches, 23 s) and one `slots` survivor. Seven more `slots` trials survived. Testing equality and dispatch on inherited Any methods also left those seven unchanged (24 / 22 launches, 80 / 72 s). The Linux total is **33 additions on 52 sites** including the 16 above.

### File initialization on 0b8cc162

Linux plan `d1ff38c400072f18e9569670449682c2a1d27b35c723db957eb6fce70af02d9e`. Nine `FileInitialization.initializationEntry` sites survived `compound` or `abstract` and one failed compilation (36 K2 launches, 114 s). With a top-level default in another file, `publish-order` caught **five changes on ten sites** (38 launches, 112 s). In all five the default ran before file initialization. Five survived. Both modes agreed on six REPORT and STRICT sites. A preliminary version also caught these five (38 launches, 112 s). Validating a supplied argument alone caught none (28 launches, 82 s).

### Binary creator metadata on 7ffb8acf

Linux plan `394880068cc0c700c88aa2d087b4bf7ba06fe0ae4a7d26baaaaacba7ccf528f8`. The `private-table` input had 18 survivors and one application failure (94 K2 launches, 208 s). After compiling the owners separately, `creator-rows` added **ten witnesses on 16 matched sites** (120 launches, 287 s). Three lacked paired coverage. Five survived and one failed compilation. Nine changed only public warnings. One selected `first` for ambiguous public and private constructors and lost five warnings. Count it once.

The two-phase mode checker compiled separate producer outputs for REPORT and STRICT. Both were identical before the reader compiled. With all passes enabled and disabled, both K2s matched Full on the application. REPORT and STRICT agreed on nine reader sites.

### Visibility on 2ac754f6 and rejected constructors on 187eae02

At nine `emitConstant` sites `defaults` failed in the application (26 launches, 136 s). `compatibility` exposed **nine warning changes** for the public, internal, protected and private queries (48 launches, 265 s).

Exclude a prototype that nested argument rejection in a list. Seven of the 20 survivors of `slots` then appeared to change value, but all seven newly threw on a valid argument. Two applications failed and 11 survived (48 / 62 launches, 312 / 396 s). With valid arguments only, one of the other 13 showed the same exception issue (36 launches, 221 s). Keep rejection in its own field and let unexpected failures escape.

On the 4,000-body plan, `creation-full` left three survivors and nine uncredited exception changes alongside two changed warnings (62 launches, 284 s). `rejections` retained those two and **added seven on 14 sites** (58 launches, 281 s). Three accepted an ambiguous creator and four changed warnings. Five survived.

Mode verification now accepts another 14 profiles with pinned source signatures. On `187eae02` both K2 versions reproduced the clean `rejections` and `compatibility` outputs and the three `class-queries` warnings in REPORT and STRICT with all optional optimizations enabled and disabled.

An indexed `NestedDefaults` producer and `ForeignReaders` consumer added no witnesses for private defaults and nested class literals. Of 27 `columns` attempts, nine survived and 18 failed compilation (122 launches, 543 s). The alternative reached 23, with 21 survivors and two compiler errors (106 launches, 505 s). It did not cover the four `needsAnnotationAccessor` checks. Retain the plain dependency case for `canRead`.

### Binary callers on 187eae02

`arguments` and `bindings` left 17 survivors, three version disagreements and one compiler failure (62 launches, 372 s). On those 21 sites `facade-keys` **added nine** by matching the provider's functions to a caller's binary references. Seven survived and five failed compilation. One newly reached property projection also failed compilation (72 launches, 386 s total). Both compilers matched Full with zero warnings in both modes and optimization settings. An extra `indexFunction` control survived both inputs (12 launches each, 53 / 58 s). Raw replay found 16 distinct additions across this plan including `rejections`.

A combined source and provider prototype gained four but lost one to a compiler error on 26 sites (86 launches, 443 s). Keep the provider caller and run `source-keys` separately. It found **four more** on 11 sites, with six survivors and one compilation failure (40 launches, 196 s). Two returned properties compared unequal to binary references even when reading and writing worked. Four extra controls in `handles` and `abstract` survived (26 launches, 136 s). Both modes and both optimization settings passed on each K2. Across 62 matched sites the split inputs and constructor checks added **20 distinct witnesses** and retained two.

### Typed constructor overloads on 1455d328

Of seven factory sites, `links` failed in six applications and one survived (24 launches, 158 s). With Full available, `factory-keys` **added six** (38 launches, 198 s). Five changed public warnings and one accepted an ambiguous overload. The dependency branch survived. Both K2s agreed with the original application, REPORT and STRICT on all three flagged calls with optimizations enabled and disabled.

### Incremental annotation retention on 1455d328

All five paired lookup mutations survived `literals` (18 launches, 66 s). Changing a Kotlin annotation from BINARY to RUNTIME **added three** in `retention-history` (98 launches, 340 s). Their unchanged query still saw zero annotations after the edit. The clean rebuild saw one, and the independent canary refreshed. Two survived. The Java history control retained its warning change (50 launches per arm, 164 / 251 s). Across both histories and factory overloads, raw replay found nine distinct additions, one retained witness and three uncredited sites.

### Binary provider consumers on b7e63873

On 18 generic token sites, `generic` had 17 application errors and one survivor (44 launches, 216 s). A frozen `generic-registry` reader **added 11** (68 launches, 351 s). Seven lost all entries, one lost both overloads, two changed bounds and one substituted class parameters for method parameters. Six applications still failed and one survived. Full and both unmodified compilers agreed, including Linux REPORT and STRICT controls with all passes enabled and disabled.

The same reader added nothing on 11 other metadata sites. `member-contract` had one survivor, six application and four compiler failures (30 launches, 191 s). `generic-registry` had five survivors, two application and four compiler failures (22 fresh launches reusing controls, 129 s).

On the Linux plan, `keys` and `abstract` left 32 survivors and two compiler failures (84 launches, 271 s). `catalog-keys` **added seven** and left 27 survivors (92 launches, 283 s). Counts stayed correct, but keys disagreed with binary references for an internal function, a suspend method, a value class or a bounded generic owner. Both K2s passed REPORT and STRICT with optimizations on and off.

On nine more Linux sites, all `callbacks` applications failed (26 launches, 89 s). `job-binding` **added one**. Both calls still returned 11, but each read the listener’s side-effecting arity getter. Six survived and two applications failed (28 launches, 94 s). REPORT and STRICT agreed on one warning per K2 with optimizations on and off. Combining ordinary and suspend callbacks lost this witness (26 launches, 83 s). Together with the catalog checks, Linux replay added **eight distinct witnesses on 43 sites**.

On 17 visibility checks across Java and Kotlin parents, `internal-paths` and a Full-backed member catalog both gained zero (44 / 46 K2 launches, 155 / 145 s). A narrower query without Full reached six, with four survivors and two failed applications (22 launches, 86 s). Neither prototype was retained.

### Annotation replacement on b7e63873

`array-roles` and `indexed-layout` left 22 survivors and four compiler errors (70 launches, 458 s). `live-policy` **added seven on 26 sites** (150 launches, 635 s). The empty arguments remained empty, but neither enum initialized after replacement. Fifteen survived, three compilations and one application failed. The unmodified caller matched Full with both optimization settings, one reported call and clean STRICT output. Together with generic registry checks, macOS replay added 18 unique witnesses on 55 sites.

Linux reproduced all seven (74 launches, 192 s). Keeping the original library reached only three of them and all three survived (16 launches, 53 s). The Linux repeats add no extra credit.

### Typed constructor initialization on a4d743e3

On Linux, `handles` had 25 survivors, four compiler failures and one application failure (70 launches, 209 s). `ticket-sales` **added three on 28 matched sites**. All three delayed class initialization until a valid call, even though the final events and both successful results matched. Fourteen survived, three compilations and eight applications failed (70 launches, 235 s). Two other baseline survivors lacked paired coverage. Both K2s agreed with Full and produced one matching REPORT and STRICT diagnostic with optimizations on and off.

### Public array literals on a4d743e3

`columns` and `module` left nine survivors and 11 compiler errors (96 launches, 290 s). `message-formats` **added ten on 20 sites** (132 launches, 385 s). Five lost the dimensions of a packet field, five lost only the string array inside a nested annotation. Seven survived and three compilations failed. Both K2s agreed with Full, REPORT and STRICT under both optimization settings.

The binary-only prototype had four phase marker mismatches (116 launches, 280 s). It earns no credit. Comparing the same annotation on a source class in the second compilation exercised the operation independently in both phases. All ten witnesses passed fresh marker checks and uninstrumented reruns. Combined Linux replay with the constructor cases found **13 distinct additions on 48 matched sites**.

### Annotation schema evolution on a4d743e3

Compile the caller against an indexed annotation library. Replace it with one that reorders members, changes defaults and adds a defaulted array. Compare the public hash with a fresh annotation built from the same fields. Reading the new getter directly produced five application failures and a harness error (114 launches, 495 s), with zero credit.

On macOS, `indexed-layout` and `array-roles` left 15 survivors, 12 compiler failures and two application failures (76 launches, 391 s). `schema-update` **added four on 29 matched sites**, with 12 survivors, 11 compiler and two application failures (130 launches, 480 s). Both K2s agreed with Full, REPORT and STRICT under both settings. All four changed only hash agreement, including the fully explicit original arguments. Linux reproduced all four (seven sites, 62 launches, 164 s). Keeping the first library instead yielded six matched survivors (22 launches, 72 s). The combined Linux replay now has **17 distinct additions on 54 matched sites**.

### Repeatable annotations and binary constructors on ca8c9627

The last five untested leads from failed applications at `1777b518` still occur in this inventory. With Full fallback, `feature-flags` **added three on 17 matched sites**. One lost four calls including both repeatable and single annotation queries. Two added warnings, one for an explicit empty enum array, the other for both binary constructors. Eight survived, four failed compilation and two changed signatures invalidated the reports. Both K2s agreed with Full, two REPORT and two STRICT diagnostics with optimizations on and off.

On Linux the controls `class-queries` and `array-roles` earned zero across 32 trials (82 launches, 247 s). The new input used 52 launches and 146 s. On macOS, `array-roles` left two survivors and three application errors (18 launches, 83 s). All three witnesses and both report errors reproduced (28 launches, 101 s).

### Property-only providers on ca8c9627

A frozen `IndexSink` reads a property-only file. Compare the exact multiset against direct references, write a clamped value through a renamed setter, then read the extension and invoke the published callback. Mixing in a top-level function hid two empty-file defects. Of 15 value changes, nine omitted all properties, three exposed only the excluded property, two lost the writable property and one kept only that property. A class-only input separately exposed two missing descendants.

On Linux, `compound` and `binary-slots` yielded 25 survivors and five compiler errors (88 launches, 260 s). `settings` and `classes` **added 17 on 29 matched sites** (132 launches, 319 s), leaving ten survivors and two compiler errors. One site unique to each arm was outside the comparison. Joint replay with `feature-flags` gives 20 additions on 46. On macOS, the prior inputs gave 15 survivors and one compiler error (60 launches, 267 s). `settings` reproduced all 15 property changes and left one survivor (72 launches, 314 s).

### Published annotation defaults on 860f6e3c

`IndexScope.inCurrentModule` matches the binary location against the output path. Compile a producer and its client to sibling directories, then load both service catalogs. For an omitted nested class literal or an omitted array containing it, a missing published accessor now has a public consequence. Full still returns the right values, but REPORT flags both uses. The explicit arguments and public literal stay warning-free. With the unmodified compiler both REPORT and STRICT are clean with optimization enabled and disabled.

On Linux, `binary-slots` gave 12 compiler errors and three survivors (78 launches, 208 s). `published-defaults` **added 12 on 15 paired sites**, leaving three survivors (126 launches, 301 s). On macOS, the prior 30 trials had 24 compiler errors, two application errors and four survivors (132 launches, 537 s). The new input gave the same 12 diagnostic changes on matched sites plus ten survivors, six compiler errors and two application errors. An unmatched site survived (184 launches, 796 s overall). A fresh macOS replay on the same 15 Linux candidates reproduced all 12 (126 launches, 500 s).

### Enum method diagnostics on 860f6e3c

The `commands` CLI compiles reflection-based help and runs normal command selection. All six changes added the public `declaredMemberFunctions` warning in help. Three repeated `bindings` credit and **three were new** where that application failed while registering inherited methods. Every new CLI run succeeded. Separately, unmodified `--help` returned `[apply]` under Full and both optimization settings on both K2s. REPORT and STRICT were clean.

On macOS, 28 / 32 launches took 129 / 126 s. On Linux they took 92 / 89 s. Joint replay with `published-defaults` on each host gave 15 distinct additions on 21 matched sites, three repeats and three survivors.

### Parent and sealed-class queries on 860f6e3c

`packet-edges` compares direct, erased and transitive parents, including a nullable argument after substitution. A sealed reply has public and private cases. Restricting the index to a sentinel leaves three public warnings. Full and both optimization settings agree on both K2s, including REPORT and STRICT checks for the plugin runs.

On Linux, `hierarchy` produced 12 survivors, 11 application and five compiler failures on 28 sites (64 K2 launches, 188 s). The new input reached 25 and **added 19** (seven results and 12 warnings), leaving four survivors and two compiler errors (98 launches, 283 s). Eight witnesses replaced survivors, nine replaced application errors and two replaced compiler errors. macOS reproduced the original 28 and all 19 additions (64 / 96 launches, 364 / 444 s). Count the hosts once.

### Numeric arguments and runtime compatibility on a0735fb1

`numeric-slots` passes a Byte to boxed Integer slots by position and name. Each rejection has a separate field. Exclude an earlier prototype that also caught failures on valid arguments. Of 12 confirmed changes, seven accepted a Java `@NotNull Integer` argument and five accepted Kotlin `T & Any` with `T : Int?`. Both call forms returned 7. Both K2s agreed with Full on the unmodified program. Enabled and disabled optimizations produced four matching REPORT and STRICT sites on Linux.

Against `platform-types`, **10 additions on 25 shared sites** replaced nine survivors and one application failure. Three sites had new coverage, including two more accepted values. `definite` reached none of the three. On both hosts the 28 new trials left nine survivors, four application and three compiler failures. The new ledgers matched byte for byte (88 K2 launches per host, 303 s macOS, 245 s Linux). Prior arms used 62 / 94 launches in 324 / 286 s including the wider Linux selection.

Of 55 `InvokerContract` sites, `handles` reached 52. Three survived and 49 failed compilation, including 48 public runtime mismatch errors (114 launches, 459 s). Zero credit. For production review, centralize repeated callable signature checks and test rejection of incompatible runtime binaries separately. The positive compiler gate cannot count rejected compilations.

The mixed numeric profile failed unmodified controls on both historical revisions. Their older argument handling cannot run this experiment. No credit.

### Portable annotation metadata on 6b0614a5

Of 4,062 bodies, 3,453 must change to pass. On 17 shared sites, `portable-tags` replaced **12 invalid reports with verified application changes**. The producer's annotation dependencies stay available in a separate reader module. Ten mutations dropped SOURCE tags alone. One lost all tags and one broke only the saved catalog. Four survived and one failed compilation. The previous `portable-binary` arm had three survivors and two compiler failures alongside the invalid reports.

Both hosts produced identical site ledgers. The two arms cost 86 and 132 K2 launches per host (429 / 540 s macOS, 224 / 321 s Linux). On a separate Linux selection, `packet-edges` and `feature-flags` together added one application change to two warnings already detected by `commands` on ten shared sites. One further warning had no paired comparison (112 launches, 328 s).

On 12 further sites the same reader **added four**, bringing the disjoint total to **16 on 29**. Three lost SOURCE tags and one literal query included an unmarked class. Seven survived and one failed compilation. The previous arm had 11 invalid reports and one compiler failure. With controls reused, the two hosts agreed (48 / 64 additional K2 launches each, 122 / 153 s macOS, 122 / 150 s Linux). Both K2s also compiled five complete portable catalogs silently under REPORT and STRICT, with identical classes (36 launches, 88 s Linux). Keep the missing-dependency test's separate diagnostic contract.

### Recursive Java bounds on 6b0614a5

On 21 paired sites `java-bounds` **added 11 witnesses**. All had version disagreements in `java-arrays`. The two inherited Java methods have a recursive `Comparable<? super E>` bound. Each changed from INVARIANT to IN on both K2s. The complete array views still expose other, differing projections. One disagreement, five survivors, two compiler and two application failures remain. Both hosts reproduced the site ledger (52 / 74 K2 launches per host, 253 / 208 s macOS, 178 / 213 s Linux). Enabled and disabled passes gave six matching REPORT and STRICT sites on Linux.

On a separate selection of class and signature generation, `receiver-types` left 24 survivors and six compiler failures (68 launches, 209 s Linux). No credit.

## Reproduce

From this branch, set `campaign` to `1777b518` or `646b0741` and `archive` to the absolute path of the matching unpacked evidence. The second archive was `paired-input-evidence`, artifact `18178786811`, ZIP SHA-256 `bfe4f8199b46a0f95eec7f82150ad470df4d235d833a55eb4460a16c95e9a233`. Reports retain IDs, locations, operators, JVM descriptors, per-input results and unused profiles.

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
*) exit 2 ;;
esac
git archive "$campaign" | tar -xf - -C "$frozen"
(cd "$frozen" && python3 -I -B "$tool" "${pins[@]}" --out "$frozen/gaps.json")
# Set compiler to the original control bundle's compiler directory. Use local mutationInputs for ASM.
python3 integration/compiler_branch_paths.py --compiler "$compiler/compiler.jar" --plan "$compiler/plan.json" \
  --plan-id "${pins[5]}" \
  --gaps "$frozen/gaps.json" --out "$frozen/branches.json"
python3 integration/compiler_version_paths.py --compiler "$compiler/compiler.jar" --plan "$compiler/plan.json" \
  --plan-id "${pins[5]}" --controls "$(dirname "$compiler")" "${pins[3]}" --out "$frozen/versions.json"
# Run the synthetic control-flow tests with the same compiler-embeddable JAR.
asm=$(PYTHONPATH=integration python3 -c 'from compiler_branch_paths import default_asm; print(default_asm())')
javac -proc:none -cp "$asm" -d "$frozen" integration/compiler_oracles/VersionPaths{,Test}.java
java -cp "$frozen:$asm" VersionPathsTest
```

For the residual experiment at `1777b518`, use an absolute `compiler` path and JDK 17. Save the last output line of the first launch as `digest` independently of the trial directory. My local pin was `d682b978824ee2da5f77f802d1b70460b25b047c7df7b33189005130e7ccd830`.

```bash
repeat_inputs() (
  cd "$frozen" && python3 -I -B "$residual" "${pins[@]}" --compiler "$compiler" \
    --out "$frozen/residual" --remaining 2 --max-passes 2 "$@"
)
repeat_inputs
repeat_inputs --check "$digest"
```

For individual inputs use the [revision-specific pilot commands](../integration/compiler_oracles/experiments.md) with the same inventory and controls on both arms.

## Next campaign

The [integrated run at `33c60d07`](https://github.com/Heapy/reflekt/actions/runs/52622413753) uses fresh `--profiles jvm suite --hybrid 4 --shards 48` controls. Review the paired gaps and runtime budget, then replay the merge with `--gate`. Preserve the 85% threshold and every body. Pilot gains cannot predict the full score.
