# Compiler mutation pilot results

For verified campaign scores, survivor counts and replay instructions, see [compiler mutation progress](../../docs/compiler-mutation-progress.md). Reproduce the following comparisons with the [revision-specific selections](experiments.md). Keep totals on different plans separate.

## Local inventories

| Revision | Inputs × budget | Bodies | Paired | Required | Result |
| --- | --- | ---: | ---: | ---: | --- |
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

## Targeted evidence

JDK 17, K2 2.4.21 and 2.5.0. Each arm ran Full, clean, coverage and restored controls. Every credited result matched without instrumentation and survived raw merge. Use the [paired pilot comparison](alternatives.md#compare-targeted-pilots) to deduplicate. Times include control setup and concurrent builds.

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

The first annotation probe caught seven and failed twice (42 launches, 244 s). Using class arrays for every member exposed both failures as successful runs with wrong spelling. The nine changes include five spelling, three hash and one equality defects. Both modes agreed on one warning. Full and Reflekt controls passed on JDK 17 and when replayed on JDK 21. On JDK 17, 11 additional spelling candidates survived both inputs (30 / 30 launches, 134 / 160 s). On [JDK 21](experiments.md#additional-selections-on-macos-arm64), all 12 survived `array-roles` (32 launches, 220 s). `annotation-keys` confirmed the nested-name change at `0521eacd3d2522b04aedbb02` and 11 survived (34 launches, 243 s). Keep that gain on its separate JVM plan.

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

The `5b9c8415` refresh matched all 21 outcomes and all 11 changed application values (52 / 74 K2 launches, 199 / 225 s macOS).

### Three-argument invocation on 5b9c8415

Of 60 selected sites, 50 hit both `callbacks` and `ledger-totals` on both K2s. The latter **added two** and repeated one. A null logical owner let a static call append to the ledger. The two new cases failed in the callback application. The older `static-receiver` input survived all three. All changes are in `ReferenceGenerator.checkedArgument`. Keep the broader callback test first. No additional witnesses came from the invoker selection.

Across all 54 ledger trials, 22 survived, 16 failed compilation and 13 failed in the application. Linux used 114 / 122 / 14 K2 launches (381 / 375 / 70 s). Both optimization settings matched three REPORT and STRICT sites. macOS reproduced the three changes and the callback comparison (16 / 20 launches, 59 / 71 s).

### Revoked private defaults on 5b9c8415

Four of 30 shared sites in `access-grants` and `revoked-defaults` **added application witnesses**. All four failed in the property test. A lost `ReflectionResolver.needsBridge` rewrite let a private method with access set to false return 9 a second time and repeat both side effects. Full has [F6](../../docs/library-bugs.md), so its independent negative control passes the last argument explicitly. The plugin must deny the call with the argument omitted. An exception while access is granted still fails the application.

Both hosts reproduced four changes, seven survivors, 12 compiler failures, two application failures and five invalid reports. One invalid report claimed the Lite adapter was missing on Kotlin calls. Keep it uncredited even though the body ran twice. The arms used 68 / 78 K2 launches per host (203 / 233 s macOS, 237 / 249 s Linux). Both optimization settings matched ten REPORT and STRICT sites on Linux.

### Dependent defaults on 8727f323

On 33 paired sites `delivery-draft` **added seven witnesses**. Three mutations skipped method defaults and four also skipped constructor defaults. The program accepts nullable values, so it can observe each missing effect and return a result. All seven had survived `omissions` and failed in the `publish-order` application. Three other mutations moved the first default ahead of class initialization in both readers. Keep `publish-order` for one further change in file initialization. The new input alone left 22 survivors and one compiler failure.

Linux ran `omissions` on 35 sites (78 K2 launches, 245 s), then `publish-order` and `delivery-draft` on 33 each (82 / 94 launches, 204 / 285 s). The same 33 comparisons on macOS matched every outcome and changed value (82 / 94 launches, 219 / 299 s including one set of controls per input). Four REPORT and STRICT sites agreed with optimizations on and off on Linux.

### Mutable properties and dependent defaults on a0a6471b

Two setter changes at `InheritedDeclaration.kt:71` removed every mutable property. Joining zero rows emitted an incomplete `settings.access|` record. Printing the sorted list preserves all visibility and grant transitions and makes `[]` observable. On 20 paired sites this **added two application witnesses** and retained 11 value changes and one warning. Five applications still failed and one mutation survived. Linux and macOS independently reproduced both ledgers and every observation. Linux used 72 / 76 K2 launches in 222 / 229 s, macOS 72 / 76 in 250 / 352 s with shared controls. The Linux mode comparison agreed at nine warnings.

On 42 sites after the binding changes, `delivery-draft` again **added seven witnesses** alongside `publish-order`. Three value changes overlapped. Keep both inputs because the draft missed one file initialization change. On Linux the two inputs left 20 / 23 survivors, 10 / 8 compiler failures and 8 / 1 application failures (100 / 112 K2 launches, 285 / 340 s).

### Bound accessor reads on 8f5f62db

`mail-annotations` **added 19 on 51 sites**. All 19 survived earlier paired tests. Eleven initialized enums before the first annotation read, five skipped both sibling scans, two delayed the setter input and one omitted the constructor. The method return values and final property write still agreed with Full. The test uses one enum-bearing method per class so JVM enumeration order cannot reorder the expected effects.

On macOS `enum-layers` reached 39 (35 survivors, four compiler failures, 86 K2 launches in 282 s). `member-contract` reached 50 (45 survivors, four compiler failures, one application failure, 108 in 367 s). The new test left 22 survivors, four compiler failures, one application failure and five version disagreements (148 in 524 s). Four of the disagreements initialized the enums too soon on 2.5.0 alone. REPORT and STRICT matched at 11 warnings with optimization on and off on both targets.

### Top-level arguments on 8f5f62db

`post-arguments` **added five on 15 paired sites**. The first prototype also annotated the function. Full 2.5.0 read that annotation during the call while 2.4.21 waited for an explicit read. Isolating two argument annotations let both versions agree. An explicit call must leave them cold. Reading the bare third parameter initializes the first two in order, and a named call exercises both defaults.

All six observed changes were disagreements under `mail-annotations`. The expanded `enum-layers` control already detected one. That control had 12 value changes, six survivors and two compiler errors on 20 sites (64 additional K2 launches in 187 s). The eight extra mail comparisons repeated three earlier changes, left two survivors, two disagreements and one compiler failure (22 additional launches in 105 s). Keep `enum-layers` first for nested arrays.

The new profile left six survivors, one disagreement and one failure each during compilation and execution. Both hosts reproduced every observation and all three warnings under REPORT and STRICT with optimizations on and off (50 launches per host in 179 / 178 s on macOS / Linux). Linux also repeated all 19 mail value changes and five disagreements (94 launches, 381 s), 23 of those comparisons against `member-contract` (54 launches, 200 s), and the 11 mail warnings under both settings.

### Service discovery on 7ea2dacc

Name and instance queries keep five enums cold. Reading a modifier loads class and superclass annotations. Discovering inherited methods reaches an indirect interface. Looking up the companion initializes its own enum. The final annotation must load before the constructor body.

Both hosts verified **14 additions on 45 shared sites** against `class-queries`, `literals` and `enum-layers`. Seven changes were in `classLookup`, four in `inspectHierarchy` and three in `getAnnotationLookup`. All replaced survivors. Keep the three earlier modifier checks, of which this test repeats one. Two more changes on eight newly paired sites lack a prior comparison.

The new profile had 17 value changes, 30 survivors, five compiler failures and one disagreement. Its 148 K2 launches took 496 s on macOS and 534 s on Linux. Controls for the comparison took 122 launches in 377 s and 158 in 494 s respectively, including 18 more literal trials on Linux. Both hosts repeated the two public warnings under REPORT and STRICT with optimizations enabled and disabled.

### Independent replacement libraries on 8f5f62db

A caller rejected under STRICT cannot supply a subsequent compiler invocation. Compile replacement libraries in their own output directory with neither the old library nor its client on the classpath. Launch the original caller with the new library only. Compare clean STRICT artifacts with REPORT even when only the library compiled successfully.

On both K2s, `schema-update` kept five application changes, four compiler failures and one application failure across ten sites (72 K2 launches per arm, 204 / 232 s). `live-policy` retained six changes on six sites (66 launches per arm, 195 / 182 s). All 16 observations matched exactly on macOS. No new credit. Both hosts verified both clean STRICT compilations with optimizations on and off.

### New annotation elements on 8f5f62db

The old library contains empty markers. Its replacement adds enum and nested enum-array defaults. Invoke two members before reading an unrelated getter and setter parameter. The reads must initialize exactly the markers on the corresponding owners. The library then renders both updated annotations.

On macOS, **three additions on 21 shared sites** reversed two survivors and a disagreement that survived a second input. The comparison includes both mail selections, `member-contract`, both `enum-layers` selections, `post-arguments` and `schema-update`. A fourth change in the decision to defer external markers had no prior paired test. Thirteen changes overlapped. Four sites survived and one application failed (174 K2 launches in 454 s).

Linux repeated four changes including both prior survivors, one overlap and the newly reached site (50 launches, 165 s). It also repeated the older enum and mail comparisons with an extra enum survivor (74 and 30 launches, 230 and 79 s). Both hosts matched eight REPORT and STRICT warnings under both optimization settings. An earlier shared-output prototype failed STRICT verification because its rejected caller could not supply the next module. Exclude its 43 trials (240 launches, 707 s).

### Static method calls on 9a8fa8d4

Call three bound JVM static methods through a recording argument map. Compare the time of enum initialization to argument reads and body entry, including nullable and unboxed value-class defaults. On 17 shared sites, **four additions** included three parameter flag changes that loaded the nullable default's annotation too early and a missing annotation read where the prior test failed during execution. `static-receiver` detected eight other changes and `mail-annotations` detected four. Keep those observations. No additional credit for 70 sites without a prior comparison.

The new arm had 16 value changes, 50 survivors, 12 compiler failures and nine application failures (214 K2 launches in 833 s on macOS). The four prior arms took 114 launches in 423 s. REPORT and STRICT agreed at both sites under both optimization settings on both K2s.

A separate probe passed smaller numeric values through inherited generic parameters. Observing their runtime types and default evaluation added nothing on 26 paired sites (22 survivors, three compiler failures and one application failure, 60 K2 launches in 204 s). Exclude a prototype catching exceptions on valid calls.

### Replacement parents on 9a8fa8d4

Compile a courier against an unannotated class and interface. Replace only the binary dependency, adding annotations to both parents and a new superinterface. Check the original caller's class flags, transitive parents and member dispatch before reading an unrelated binary class.

On macOS, **five additions on 27 shared sites** reversed survivors. Three lost all parent initialization, one missed both interfaces and one skipped the unrelated class. The sixth change also failed under `class-queries`. `service-discovery` and `kotlin-relays` added no overlapping credit. The three earlier selections took 100 K2 launches in 369 s and the replacement arm took 150 in 460 s with 21 survivors. Both K2s agreed at four warnings in REPORT and STRICT under both optimization settings.

### Private siblings on 51dd8b77

Look up a named companion by class token. The private sibling before it and the companion each inherit a different enum annotation. A later sibling stays cold until queried. A second owner without a companion must visit both its children. At `9a8fa8d4` both K2s loaded the later sibling first and missed both children of the second owner. The unmodified compiler now agrees with Full.

Of 17 paired changes on macOS, 15 repeated earlier credit. **One addition on 24 shared sites** reversed a `creator-rows` survivor, changing which siblings initialized and in what order. Another omitted all nested reads without a prior paired comparison. Five survived and five failed compilation. `store-providers` used 96 K2 launches in 314 s, `service-discovery` and `creator-rows` used 186 in 601 s. Both K2s matched two public warnings in REPORT and STRICT under both settings.

### Application properties on f8f88e33

`product` checks two properties named `annotations`. Only the KClass read and its `isFinal` query belong in the report. With no implicit null check in the application, a false positive on the ordinary getter, business method or print call has a unique source position and a verifiable signature.

Independent replay verified **three additions on nine shared sites**. All three incorrectly warned about all three ordinary calls. One lost the two real queries as well. `owned` had seven invalid reports and two survivors (28 K2 launches in 73 s). `product` retained four invalid reports and two survivors (34 launches in 95 s). The original compiler produced no warnings in REPORT or STRICT under either optimization setting on both K2s on macOS.

### Incremental nested annotations on f8f88e33

`header-history` adds an enum default to a marker on the superclass of a private nested class. Require the previous and clean outputs to match Full. The canary must observe the edit. The unmodified plugin refreshes both the nested owner and the caller through their annotation dependencies. Full needs neither refresh.

**One addition on one shared site** in `AnnotationAccess`. The plugin control and both mutant runs rebuilt the annotated class. The mutation skipped the two additional files. The unchanged caller returned the correct companion with no enum initialization on both marked and plain runs. A clean rebuild initialized it. The macOS history took 50 K2 invocations in 143 s including the drivers and refresh iterations. `service-discovery` survived (ten invocations in 56 s). The three application snapshots are independent of the private lookup messages, which only check that the edit ran as planned.

### Excluded companions on f8f88e33

`pickup` compiles the consumer separately with only a sentinel indexed. At `51dd8b77` both K2s loaded a later sibling first and missed the private child on the second owner. The new compiler matches Full. REPORT and STRICT were clean on both K2s with optimizations enabled and disabled.

The first comparison with `compatibility` found 20 new application changes. Including `message-formats` reduced this to **15 additions on 48 shared sites**, all former survivors. Five affect collecting classes, four replacing literal queries, three calling the nested reader and three publishing or retrieving the reader flag. Exclude three more changes on five sites without a prior paired comparison. Five application changes and one warning repeated prior credit.

On macOS `compatibility` had 44 survivors and four compiler failures (112 K2 launches in 326 s), `message-formats` had ten survivors (106 in 286 s), and `pickup` had 18 survivors, ten compiler failures and one application failure (326 in 882 s). The combined replay with `header-history` and `product` yielded **19 distinct additions on 58 shared sites**.

### Incremental policy controls on f8f88e33

Repeat each clean history with a fresh cache per policy and optimization setting. Compare application values, all three class snapshots and the edit sequence. The warning-bearing Java history needs a successful initial compilation, so a STRICT rejection cannot serve as its next input.

`header-history` and `retention-history` both matched REPORT and STRICT under both settings on both K2s. Each used 42 K2 invocations including drivers and refresh iterations (84 and 78 s on macOS). The retention edit also survived the previously detected header mutation (42 invocations in 91 s). The combined 19 additions are unchanged.

### Literal filtering before JVM name lookup on ae8420e3

Two subtype and two annotation queries each discard a different JDK class and retain a local type. Full filters the same roots at runtime. The application agrees even when early selection is lost, but REPORT then requests four inaccessible annotation lookups. Each query kind must supply both exact call sites with distinct roots. Two unaffected SOURCE warnings surround the queries. The independent K2/JDK 17 INFO, mode switches, marker isolation and plain repeats are mandatory.

All 11 sites survived `portable`. Seven invalid reports, two compiler failures and two application failures in `portable-binary` stay uncredited. Five reached `portable-factories`, with two survivors, two application failures and a compiler failure. Independent replay with all three comparisons found **8 additions on 11 shared sites** at `Portable.visitCall` lines 58–63, each with all four lookups. Two application failures and one compiler failure remain. The same IDs were uncredited at 33c60d07, which needs its own replay.

The macOS costs were 62 K2 invocations in 176 s for the binary reader, 30 in 83 s for the plain catalog, 18 in 50 s for the factory test and 94 in 269 s for the new reader.

The separate STRICT controls reproduced both missing-marker errors at exactly the REPORT sites in both readers. Only `portable-binary` also reported the two JDK lookups. The clean `portable-tags` reader compiled identically under both policies. Each K2 used a separate producer per policy. These checks used 14, 14 and 12 K2 launches in 21, 22 and 19 s for `portable-filter`, `portable-binary` and `portable-tags` respectively. No rejection enters the score.

### Inherited interfaces on ae8420e3

A shipping hierarchy combined class flags with annotation initialization and member lookup through unindexed parents. On both K2s the unmodified compiler now agrees with Full, including the two parents missing on f8f88e33. REPORT and STRICT agreed with optimization on and off. Of 58 paired sites, 21 changed results, 28 survived, four failed compilation and five failed at runtime. All 21 changes already appeared in `service-discovery`, `packet-edges` or `release-parents`. The prototype used 168 K2 launches in 615 s on macOS and stays out of the default set.

### Getter views on b5862c48

Read one parcel label as a property and with `call` on its getter, a function and a callable. Three recognition changes made the derived views warn about unsupported calls while the base kept its indexed warning. Another change incorrectly warned on both objectInstance queries. The measured difference is the public warning text and position. Report validation checks the permitted declaring classes at each site and fixes the dispatch receiver to KCallable. Changing just the declaring class earns nothing.

On macOS, `migration` had 11 invalid reports and one survivor (34 K2 launches in 143 s). `product` covered nine of these sites, with three warnings on ordinary calls, four invalid reports and two survivors (34 in 80 s). `dispatch-views` added **four witnesses on 12 shared sites**, with seven invalid reports and one compiler failure (42 in 130 s). It misses all three `product` witnesses, so keep that input first for surface selection. Replacing a fourth reflective invocation with the direct read avoided a compiler failure in the prototype and recovered one of the four witnesses. Both K2s agreed with Full and gave four matching warnings in REPORT and STRICT under both settings.

### JVM ancestor lookups on c9e79149

The two adders share a package-private parent and an exported interface. Neither depends on the concealed annotation on the Optional classes. Compare the two sets of transitive ancestors to Full. Require both catalog roots to report the same unexpected name lookup between two fixed missing-marker warnings, with a matching K2 and JDK 17 banner.

On macOS `portable-binary` had three incomplete reports and six failed applications (54 K2 launches in 131 s). With `portable-parents` both queries requested Striped64 at two sites and Serializable at two more. Independent replay found **four additions on nine shared sites**, three survivors and two failed applications (70 launches in 126 s). Both K2s reproduced the two marker errors under STRICT without any other diagnostics (14 launches in 21 s). Replaying the 38 earlier literal-filter trials preserved all eight witnesses and every failure.

### Mutable properties and shared getters on b5862c48

All ten `SharedReferences.isSimpleGetter` sites reached `keys`. Two changed reference identity, six survived and two failed compilation. Of the two sites also reached by `access-grants`, one repeated a known change. The other removed the public setters for the computed and stored properties, leaving only the private and restricted setters. This survived `keys`, `handles` and `accessors`. A separate prototype exposed the same missing write by reading a subtotal after a setter call (one change, 20 survivors and three compiler failures across 24 sites, 58 K2 launches in 154 s). Keep the existing visibility test and prioritize it immediately after keys and the suite.

Replaying the union confirmed **one addition and two retained on ten shared sites**. Combined with the getter views, five added and five retained on 22 shared sites. On macOS, `keys` used 32 launches in 107 s, `accessors` and `handles` used 22 in 77 s and `access-grants` used 16 in 51 s. The second selections for keys and access grants reused their frozen controls. Both K2s reproduced all nine warnings under both policies and optimization settings.

An additional 23 shared-reference and metadata trials with `access-grants` and the same controls gave 21 survivors and two failed applications (46 launches in 155 s).

### Annotation text across JVMs on c9e79149

`transit-labels` checks the exact string of each annotation separately. The nested enum-bearing annotation and marker isolate nested names. Top-level annotations exercise a nonempty enum array, a nested class literal and a class array. The enums override `toString`. Both Full and the plugin must match binary names and rendered enum values before JDK 19, canonical names and enum constants thereafter. No internal version flag enters the observation.

On BellSoft 21, `array-roles` had 19 survivors and one compiler failure (48 K2 launches in 171 s). `annotation-keys` caught one nested-name change, with 12 survivors and three compiler failures (42 in 148 s). The new input retained that change and confirmed **15 additions on 21 shared sites**, six in `versionSensitive`, five in `legacyText` and four in `render`. Three survived and two failed compilation (82 in 270 s). The first draft caught 14, with three compiler failures, one application failure and three survivors (78 in 250 s). Nesting the scalar enum and making the tag a marker let two more runs finish and show incorrect spellings.

The same 21 IDs on BellSoft 17 gave **zero additions**. The new input had 19 survivors and two compiler failures (50 in 158 s). The prior key test had 13 survivors and three compiler failures on 16 shared sites (40 in 140 s). On each JVM, both K2s agreed with Full and compiled the unmodified reader without warnings in REPORT and STRICT with optimization enabled and disabled. Keep the two host plans separate.

### Inherited method array bounds on c9e79149

`array-bounds` substitutes `Array<String>` and `Array<Array<Int>>` into `U : T`. Check the classifier of the upper bound, the parameter and the result for both `Array<U>` and `Array<Array<out U>>`. Also require the element type to reference the method parameter. Both K2s agreed with Full on these reference-array bounds and reproduced four warnings in REPORT and STRICT under both settings.

On macOS `generic` had five survivors, 14 compiler failures and eight application failures (62 K2 invocations in 152 s). The new input confirmed **three additions on 27 shared sites**. Seven additional sites at `GenericTokens.arrayClassType` lines 32–33 share IDs with sites that had no hits at 33c60d07. Here four of those lost the component class in both parameter and result, despite a correct upper bound. Three survived. These four lack a paired previous trial and are excluded from the three additions. In total seven changed values, nine survived, 14 failed compilation and four failed at runtime (90 in 317 s). Each arm reused its frozen controls for the additional array helper.

### Callable flags and accessor dispatch on c9e79149

The same mutable property goes through erased, unbound and bound accessors before an operator reads the result. Compare all 17 warnings. The operator and infix checks changed from indexed fallback to unsupported in one mutation and the late-initialization check changed in another. Both survived `method-parameters` and `method-owners`. One broke the `intersections` application and one broke `accessors`. Neither failure counts.

On macOS `mixer` confirmed **two additions on 16 shared sites** with 11 survivors and three compiler errors (46 K2 launches in 180 s, second selection reused controls). The five prior selections used 38, 28, 30, 34 and 16 launches in 149, 75, 78, 146 and 64 s, respectively, in command order. Keep the two warning changes from `method-parameters` and the one from `origin-queries` that also appears in `accessors`. The latter failed compilation with `mixer`. Both versions passed the four policy and optimization combinations (33 s).

Replaying the union with the JVM ancestor and array bound comparisons on BellSoft 17 gave nine unique additions and three retained on 52 shared sites. Four more changed on seven newly reached sites. The BellSoft 21 annotation experiment uses a different plan.

### Bound property signatures on 67c60180

Read prices before items. A bound getter must initialize the enums from the map key and nested nullable value, then the list item on its own first read. Calls do not initialize the spare result. Of 18 paired value changes on 34 `shelf` trials, 17 suppressed every initialization and one kept only the spare. Eight survived, seven failed compilation and one disagreed across versions. Giving each model a field recovered one change that previously failed compilation on 2.5.0 when the signature group list was empty.

Keep `service-discovery` and `class-queries` alongside `shelf`. Replaying both selections against those two inputs, `mail-annotations` and `binary-labels` confirmed **17 additions and nine retained on 39 shared sites**, including one overlapping change with service discovery. Every addition had at least one previous survivor. On macOS, the four earlier inputs in command order used 64, 26, 46 and 40 K2 invocations in 177, 90, 170 and 157 s. The two final selections shared controls and used 112 launches in 445 s. Both versions matched Full. All eight warnings passed REPORT and STRICT with optimization enabled and disabled (26 s).

The array comparison repeated the three additions on five shared sites and four changes at seven newly reached sites (18 and 46 launches in 65 and 186 s). Together these comparisons yielded 20 distinct additions on 44 shared sites of this plan. Keep the prior plan separate. Both versions passed the mode checks for arrays, annotation text, getter views, setter visibility and portable parent queries.

### Runtime catalog choice on 67c60180

All roots carry annotations. Select twice through a function that returns a different annotation on each call. Check order, deduplication, singleton and data flags, and factory availability without invoking the factory. Full and the JVM portable compiler agreed on both K2s, including two evaluations. The REPORT and STRICT comparison stayed quiet (18 s).

Independent replay confirmed **six additions on 18 shared sites**. Two mutations lost both selections while still evaluating the selector. A third skipped both evaluations. Two removed regular factories and one lost the singleton factory. The new input also had two survivors, nine application failures and a compiler failure (56 K2 launches in 202 s). `portable-views` had three survivors, nine application failures and six compiler failures (44 launches in 157 s). `portable-factories` had one survivor, ten application failures and six compiler failures on 17 sites (42 launches in 169 s). Two additions reversed survivors. Four had only failures on the earlier inputs.

Replaying the union with bound getters and array bounds on this plan gave 26 distinct additions and nine retained on 62 shared sites.

### Multi-member annotation text on 67c60180

`delivery-labels` checks `value=` with an explicitly empty second member in either order. The enum in the overridden default must initialize. A directly constructed key must match in both directions. Full and both unmodified compilers agreed, including restored and coverage builds. Enabled and disabled REPORT and STRICT each checked one position per K2.

Replay verified **one new change on 17 shared sites**, retaining four with `annotation-keys`. Both versions originally failed to compile the singleton case at `AnnotationObject.text` (exit 2). The multi-member program ran successfully and produced the wrong label in both marked and plain runs. Ten survived and four failed compilation on the new input. The three pilots used 48 K2 launches in 146 s, 50 in 130 s and 34 in 105 s respectively. The union with the earlier groups on this plan has 27 additions and 13 retained on 79 shared sites.

### Constructor argument headers across two revisions

`admissions` invokes a typed constructor before requesting its binary-only annotations, calls it reflectively, then calls a generic constructor whose erased bound carries an enum default. Check initialization order, absent runtime markers, null arguments and a repeated call. Full, control, coverage and restored runs agreed. Enabled and disabled REPORT and STRICT each verified all five positions on both K2s.

- `8648b554` gave **12 additions on 19 shared sites** against `generic` and `mail-annotations` (46 K2 launches in 159 s and 26 in 109 s). Across 21 sites the new input used 74 in 249 s with five survivors, three disagreements and one application failure. A prototype also exercising a setter produced four paired changes and 13 disagreements in 58 launches over 242 s. The two versions can initialize the setter type at different times. The independent constructor program retains all four and observes eight more.
- `1271226d` gave **10 additions on 22 shared sites** against `generic` and `shelf` (52 in 157 s and 48 in 166 s). One further change had no earlier comparison. The new input used 74 in 266 s over 22 trials. Six survived, two disagreed, two failed compilation and one failed at runtime. No results transfer between inventories.

### Keeping diagnostic witnesses inside four inputs

The proposed schedule retained eight earlier detections and restored nine public warning changes on 24 common sites at `fccd5223`. Compare the first four profile pairs below, retaining the old inputs on the second arm too. Include `compatibility` and `hidden` on both arms. Five sites still survived and two failed compilation. Two additional sites survived without a paired comparison. The ten pilots used 316 K2 launches in 1,057 s.

- `creator-rows` distinguished two class modifier decisions and a companion field after `abstract` or `compatibility` survived.
- `rejections` observed two default constructor decisions where `creation` had failed at runtime.
- `packet-edges` distinguished two forms of dispatch after `dispatch` survived. `origin-queries` exposed both resolution decisions where `compound` failed compilation or execution.

All nine were previously known on `33c60d07`. Replaying the four-input schedule over those earlier controls restored these nine profile choices with zero new omissions. Neither the schedule simulation nor this comparison adds to historical credit.

### Bound getter types across dependency replacement

`published-types` reads an overloaded property on a client compiled against plain types. The replacement adds a superinterface and annotates the former types. A second getter combines a local annotation and an inherited parent inside nested generics. Read the earlier getter again to catch duplicate work. Full, control, coverage and restored programs agreed. REPORT and STRICT checked all three positions in each optimization mode on both K2s.

- At `67c60180`, the new input detected 15 changes in 28 trials with ten survivors and three disagreements (188 K2 launches in 550 s). A simpler client without the local annotated type missed one of those changes (184 in 565 s). Replay with `release-parents`, `service-discovery`, `class-queries` and `shelf` retained 17 and added **two on 30 shared sites**. Both had survived. One omitted `region`, the other both `kind` and `access`. The comparisons used 240 additional launches in 776 s, reusing three sets of controls plus the earlier `goods-items` pilot. The union with the prior groups on this inventory has 29 additions and 22 retained on 95 shared sites.
- At `06e338ce`, `release-parents` changed none of five and `shelf` changed three of seven (36 launches in 95 s and 28 in 119 s). `published-types` retained those three, omitted both `kind` and `access` on a newly paired site, survived three and failed compilation once (64 in 190 s). [Incremental replay](incremental-score.md) confirmed four of all eight changed positions. The additional position has no earlier paired comparison.

All 11 constructor witnesses from `tickets-repeat` remained on unchanged methods at `06e338ce` and again at `914d1d20` (52 launches in 199 s and 52 in 210 s). Both modes checked all five positions on each K2. These repeats add no new detections.

### Missing constructor arguments at 914d1d20

`manifests` requires `callBy` to reject a missing argument and identify its name. It observes when rendering the rejection initializes annotations on the inner value of a map and the key of a nested map with a star projection. Valid retries check a dependent count and both constructor effects. Full, control, coverage and restored runs agreed. REPORT and STRICT checked seven operations including six fallbacks on each compiler with optimizations enabled and disabled.

Replay added **five on 29 shared sites** at `AnnotationAccess.needsCallerHeaders` and retained all 11 earlier `admissions` changes. Four nested type decisions survived `member-contract`. Another previously failed compilation on both earlier profiles. Four changes lost both initialization events, the fifth only the key. The new input changed 12 of 25, with ten survivors, one disagreement and one failure each at compile time and runtime (82 K2 launches in 412 s). `manifest-contract` used 24 launches in 130 s and `tickets-other` used another 22 in 133 s reusing the `tickets-overloads` controls. The schedule with these three measured profiles retains a witness at all 16 sites.

### Excluded overloads at 914d1d20

`freight` keeps an excluded binary class cold through name and companion reads. Enumerating functions triggers a zone default. A property alongside an inherited overload adds a range default. Repeated enumeration checks counts and effects. All 17 changes omitted both effects with the same member counts. Full, control, coverage and restored programs agreed. REPORT and STRICT checked ten operations without fallback in both optimization modes on each K2.

Replay with `pickup`, `shelf` and `published-types` retained 13 and added **two on 39 shared sites**. A zero test in `FileAnalyzer.needsHeaderReader` survived `pickup`. A boolean test in `NestedAnnotationReaders.build` failed compilation there. Eight further changes on 11 newly paired positions have no prior comparison. The four measured inputs retain a witness for all 23 detections across 198 changed positions. Of the 148 still unpaired, `OverloadHeaders` accounts for 126. This fixture reached 95 of them only on 2.5.0 and neither K2 reached 31.

The 45 trials cost 262 K2 launches in 1,235 s with 20 survivors, six compiler errors and two disagreements. The earlier inputs used 172, 30 and 68 launches in 375, 154 and 212 s respectively.

### Constructor coverage after the generic bound change

At `d5010b88` the two inputs repeated with clean Full, control, coverage and restored programs. REPORT and STRICT checked five calls on `admissions` and seven on `manifests` in both modes on both K2s. Together they detected **18 of 56 changed positions**. Eleven shared sites had no confirmed change. Of 24 without paired coverage, the version scan flagged 21, including all 18 positions inside the recursive bound check.

- `admissions` detected 13 of 25 (seven survivors, two compiler errors, one application error and two disagreements) in 84 K2 launches and 623 s.
- Adding `manifests` retained 13 and detected **one more on 25 shared positions**, a null check in `AnnotationAccess.marked` where `admissions` failed compilation. Four further changes were newly paired. The 28 trials included 14 changes, 11 survivors, one compiler error, one application error and one disagreement (92 launches in 647 s).

All earlier changed constructor sites were in modified methods. Compare these results within this revision.

### Recovering missed witnesses at ef396648

On the [pinned selections](experiments.md#additional-selections-on-macos-arm64), compare the first 12 `recheck-` pilots through `recheck-flags` against all 23. Both sides tested the same 15 positions. The baseline detected two (`scope` and `creation-full`). The additional inputs detected **13 more**, with 12 application changes and one public call count from `handles`. An additional `creation-full` value change introduced a rejection and earned zero. The 38 trials also included six survivors, 11 compilation failures and five application errors. The comparison used 316 K2 launches, four javac launches and 1,396 s summed across workers. `recheck-flags` reused verified `member-contract` controls.

Eleven positions match unchanged methods from `33c60d07`. Four in `Discovery`, `IndexGenerator` and `CallableMetadataGenerator` were fresh checks in changed methods. The 13 fresh comparisons overlap the historical routing improvements and cannot be added to them. On the 22 measured profiles alone, the four-input schedule omitted two witnesses with the `a4a51597` preferences and none after the change. The [full archive review](experiments.md#check-the-four-input-schedule) uses many more profiles. Only another campaign can measure the integrated result.

### Header reads after query specialization at e808b536

Among 76 header and query positions changed since `d5010b88`, `pickup` reached 62 and detected 24. Adding `freight` retained 24 and detected **one more**. The replacement of a literal query dropped both enum initializations while returning the correct member counts. `pickup` failed compilation there. One further position survived on `freight` alone. Of 13 without paired hits, nine have a version guard. REPORT and STRICT agreed in both optimization modes on each K2.

The 114 trials across both profiles included 29 application changes, two diagnostic changes, 50 survivors, 20 compiler errors, one application error and 12 disagreements. These include three earlier `freight` witnesses on unchanged methods. Replaying all five `orders-` selections against the corresponding `914d1d20` controls reproduced **12 of 13** earlier site/profile observations on six sites. `SignatureHeaders.getForEnumeration` retained its bytecode but lost the 2.4.21 hit on `freight`. Its sole direct caller in `NestedAnnotationReaders.call` now requires JVM annotation lookup. No credit for the one-sided hit. Total for the five selections was 694 K2 launches in 2,312 s with `orders-leaf` controls reused for `orders-pickup-check`.

A separate contextual extension property experiment distinguished the same two missing setters as `access-grants` and added none. Context and extension slots stayed distinct in the public getter and setter calls. On 28 trials there were 17 survivors, two compile failures, three application failures, four version disagreements and those two detections. With the earlier `slots` and `access-grants` comparisons it cost 98 K2 launches in 501 s. The prototype was left out of the campaign.

### Covariant return types at ef396648

On all 16 positions of `InheritedDeclaration.inheritedDeclaration`, `supplier-types` turned **14 survivors** of `hierarchy` into verified value changes. Two compiler errors persisted. Both Java parents expose the same method names through different bounds. A Kotlin intersection in either order and its child must select the narrower return for scalar, list, array and generic methods. Nine changes widened only the broad-first case and its child. Three widened all cases. Two changed nullability.

Full, control, coverage and restored programs agreed. REPORT and STRICT checked nine operations with two warnings per K2 in each optimization mode. Compare `offers-before` (32 fresh K2 launches in 160 s reusing `recheck-hierarchy` controls) with `offers-select2` (68 K2 and two javac launches in 282 s).

On 12 separate array and type positions, add `offers-platform` to `offers-variants`. One application changed an invariant Java array argument to an out projection. Six survived, four failed at runtime and one disagreed across K2s on both inputs. With the earlier controls this used 50 more K2 launches in 246 s. Replaying all four selections with the `recheck-` comparisons confirmed **28 distinct additions on 43 shared positions**, two retained, 13 uncredited. The 23 measured profiles kept a witness at all 30 detected positions within four inputs. This is a pilot comparison only.

### Flexible array projections at ef396648

On all 17 positions in `hasFlexibleArrayElements` and `containsFlexibleArray`, the four original focused inputs detected 13 changes. `java-arrays` found 12 and `generic` one. Two application errors on `java-arrays` received no credit. Adding `platform-types` retained all 13, repeated the projection change above and left three survivors. Use `offers-platform` for the four overlapping positions and `flexible-platform` for the other 13. Ignore the eight unrelated positions present only on the added side.

The five `flexible-` selections ran 40 trials in 553 s with 140 fresh K2 and two javac launches, reusing the matching `recheck-` generic and platform controls. The two mode checks took 67 s. The combined replay on 56 shared positions still has **28 distinct additions**, 15 retained and 13 uncredited. The four-input planner scheduled a witness at each of the 43 detected positions. On `33c60d07` plus 26 pilots the same two earlier omissions remained among 1,769 positions with witnesses.

### Nested annotation replacement at ef396648

On 29 shared positions, `schema-update` and `indexed-layout` produced 38 survivors, one compiler failure and one application failure across 40 trials. Adding `hub-upgrade` found **six new changes**. One returned a stale hash for a marker that gained a field. Five embedded old nested defaults, including `shop:1:false` where `shop:7:true` was expected. The new input alone left 20 survivors, two compiler failures and one application failure. Its old caller uses the new library at runtime. Both K2s agreed with Full on all controls, public fields, hash comparisons and three warning-free calls. REPORT and STRICT passed with and without optimization in 48 s.

Use the three original `hubs-` selections on both sides, adding `hubs-frozen` and `hubs-nested` only on the second side. They used 148 and 154 fresh K2 launches in 419 and 466 s respectively, with same-profile controls reused for `hubs-immediate` and `hubs-nested`. The combined replay with the Java and routing comparisons has **34 distinct additions on 85 shared positions**, 15 retained and 36 uncredited. All 49 detected positions retained a witness under a four-input schedule for the measured profiles.

A separate incremental experiment expanded an empty annotation inside another annotation’s default. The unmodified query rebuilt and its hash changed from 0 to 426082 on both K2s. Three mutations in the lookup at `AnnotationGenerator.kt:42` survived. A second invalidation path may suffice. No equivalence conclusion follows.

### Marker selection and unchanged witnesses at bccd7bf0

Replay all the `bccd7bf0` and `97f37f20` selections except `marker-final` and `stamp-existing` on both sides. Add `stamp-existing` on the second side. On **99 shared positions**, 68 retained their detection, **one gained a witness** and 30 had none. All three marker checks survived `marker-edges`. The existing `transit-labels` exposed one nested spelling change, one survivor and one compiler error. Both four-input schedules retain all 69 known witnesses on these controls. The new preference protects nested names when other profiles compete. No campaign gain is inferred.

An alternative extended `annotation-keys` by putting a nested marker on the class carrying the array annotations. This detected the same change but turned three of its 14 earlier detections into compiler errors. Keep the two fixtures separate. The original, extended and independent marker runs used 64, 62 and 16 K2 launches in 264, 204 and 62 s. The three `default-` runs plus `stamp-marker` used 304 launches in 797 s.

Compared with the 20 prior positive selections on `ef396648`, all **51 public observations at 48 unchanged sites** reproduced exactly. Five came from `default-hubs`. The 16 `resume-` runs supplied 45 application changes and one public diagnostic change (338 K2 and six javac launches in 1,220 s). Of the 38 positions in changed methods, seven had verified changes on 37 tested. On the separate adapter plan, the Lite availability check produced two new fallback warnings on each K2 (12 launches in 32 s).

### Annotation order, generic parents and binary getters

At `bccd7bf0`, also add `parcel-walk` to the second side of the marker comparison. The unmodified `ef396648` compiler initialized the explicit enum before a nested default on both K2s. The corrected compiler and Full agreed on default first. Of 23 paired trials, six changed the order, 14 survived and three failed compilation (66 launches in 192 s, both modes in 26 s). The combined replay has **seven additions on 99 shared positions**, 68 retained and 24 uncredited. All 75 detections keep a witness within four measured inputs. The changed methods now have 13 confirmed positions among 37 tested, with the separate Lite check unchanged.

At `b96787c8`, use `parent-before` and the three `descriptor-` selections on both sides. Add `parent-stock`, `wire-only` and `board-unit` on the second side. This gives **18 additions on 40 shared positions**, 15 retained and seven uncredited. One extra detection has no earlier pair. All 34 detections fit the four-input budget on these controls. Separately, `parcel-parent` and `stamp-parent` reproduced all seven previous public observations on unchanged methods (44 launches in 150 s).

- Reading bound getter parameters on generic parents exposed 15 more initialization changes than `service-discovery`. Keep both inputs because one shared change appears only on the original. Each ran 25 trials. The original had three changes, 21 survivors and one compiler failure (64 launches in 272 s). The new input had 17 changes, seven survivors and one compiler failure (92 launches in 338 s).
- The original descriptor inputs used 116 launches in 476 s with reused controls for `descriptor-unit`. A pair of boxed array overloads exposed two changes. A Unit getter with annotated receivers exposed a third. The other three trials failed compilation (38 launches in 130 s for the two additions). These three IDs had exhausted the original inputs at `33c60d07`. Only the new inventory was tested here. All three profiles passed REPORT and STRICT with optimization enabled and disabled on both K2s in 66 s.
- A separate erased invocation experiment varied array component types and default arguments. It added nothing to the one detection on 26 shared positions. Its 27 trials produced 21 survivors, three compiler errors, two application errors and the known change (64 launches in 210 s). Omit this input.

### Field scans and prior observations at dc21b21e

On `b96787c8` both unmodified targets missed the two field initializers that Full executed on the BINARY getter read. On format 50, Full and Reflekt agree on the cold SOURCE getter, the two initializers in declaration order, an empty property annotation list and a repeat read. Both mode checks passed on both K2s in 22 s.

Use `fields-prior` on both sides and add `fields-scanned`. Of **30 shared positions, five gained a witness**, six retained one and 19 had none. All five lost both initializers. Four were in field registration. The fifth had previously disagreed across K2s in the deferred member read. Three more positions had no paired baseline. Two changed and one survived. All 13 detections retained an input within four slots on these controls. The original had 14 survivors, eight compiler errors, one application error and one disagreement (80 K2 launches in 273 s). The new input had ten survivors, nine compiler errors and one application error (100 in 336 s).

For the [method comparison](incremental-score.md) supply the preceding parent and descriptor selections and the six `refresh-` pilots. All **42 public observations at 34 unchanged positions** reproduced on format 50 (224 launches in 849 s). Adding both field runs, `parcel-ordered` and `invoice-old` gave 109 tested and 31 confirmed among 208 changed positions. Of the 99 untested, 73 had paired coverage, 16 had no hits and ten reached only 2.5.0. The order and replacement baselines used 102 and 192 K2 launches in 311 and 619 s respectively.

### Enum order and public provider selection on format 50

Use the [2d260efd selections](experiments.md#additional-selections-on-macos-arm64). Start with `fields-prior`, `parcel-ordered`, `invoice-old`, `provider-before`, `schedule-hubs` and `schedule-schema`. Add `fields-scanned`, `offer-ordered`, `billing-add` and `provider-print` to that same baseline. Raw replay found **24 additions, 27 retained and 80 uncredited on 131 common positions**. Fourteen additional positions lacked a paired baseline. Three of those changed. With the six refresh pilots, 145 of 208 changed positions were tested, 54 detected, 44 pending with pairs, nine unseen and ten reached on one K2. No lost observations on the 34 unchanged positions.

- `billing-add` reproduced the previous compiler’s reversed initialization order on three mutations. Both K2s returned the correct field values but initialized `service` before the newly added `zone`. Three survived, 12 failed compilation and nine failed at runtime (124 K2 launches in 319 s).
- `offer-ordered` compared initialization to the executing JVM’s own method order. Nine changed, 27 survived, eight failed compilation and one failed at runtime (118 in 374 s). Supplying `price = Price.LOW` explicitly gained one but lost four across 21 positions including two K2 disagreements (64 in 176 s). Keep the omitted price. Different JDKs may encounter different orders.
- The frozen `print-registry` reader observed five missing class and object sets, one missing function list and two typed queries selecting only a generic or suspend function. Six survived, five failed compilation and seven failed at runtime (78 in 195 s). `provider-before` had 17 survivors, three compiler and three application errors (46 in 133 s reusing controls). The two typed queries address gaps at the corresponding lines of the historical 33c60d07 run.
- `schedule-hubs` detected three changes, including the one detected by `schedule-schema`. They had 22 and 24 survivors and three and two compiler errors respectively (118 in 300 s with reused controls and 126 in 302 s). Prioritize the expanded marker when the suite occupies one of four slots.

Both K2s passed REPORT and STRICT with optimization enabled and disabled on the three new inputs (95 s). The runtime update at `34230828` preserved all 4,671 positions. The four `spring-` pilots repeated all **33** selected public observation pairs (190 in 485 s). The three mode checks passed again in 89 s.

### Provider routing and unchanged methods

Expand the preceding 131-site comparison on `2d260efd`. Put `provider-slots`, `provider-members`, `provider-defaults`, `provider-partitions`, `provider-scope` and `provider-settings` on both sides. Add `provider-generic`, `provider-local` and `repeat-statics50` to the second side. On 138 common sites the replay found **28 additions, 34 retained and 76 uncredited**. Six new detections and two earlier detections now also in the baseline explain the change from 24. Another 24 detections on 36 sites lacked paired comparisons. On the 17 measured inputs, `c1934933` reduced omissions among 86 known witnesses from three to zero. The two historical omissions among 1,769 did not change.

- On 14 member registration sites with paired baselines, four lost the generic member list, one lost an abstract constructor and one lost all enum statics. Eight remained uncredited. The eight extra `provider-` runs took 240 K2 launches in 883 s for 12 value changes, 31 survivors, 12 compiler errors and 17 application errors.
- For [method comparison](incremental-score.md) use the original `33c60d07` campaign and all 33 pilots under `2d260efd`. Of 1,471 mapped witnesses, 59 reproduced exactly, four survived, 155 had paired hits without trials and 1,253 lacked their original input. Three losses were in `array-roles` and one in `live-policy`, at `AnnotationGenerator.initialize` and `AnnotationAccess.mayOmitEnum`. Both inputs read class annotations. The JVM header read can initialize the enum before the generated default reader runs.
- The three `repeat-…50` selections, `recheck-slots50` and `schedule-policy` used 384 launches in 1,557 s. Of 94 trials, 58 changed, 32 survived and four failed compilation. `repeat-invoice-order` added a compiler error and a survivor (six more launches in 28 s). All four `spring-decoder` observations repeated on the updated runtime at `34230828` (26 launches in 92 s).
- `format-resolve` failed 30 compiles and one application (62 more launches in 237 s). On 12 inherited annotation sites `board-before` and `board-after` had the same five survivors and seven compiler errors each (34 and 24 launches in 151 and 112 s).

### Method annotation defaults

On the [format 50 plan](experiments.md#additional-selections-on-macos-arm64) compare `shipping-local` and `shipping-refresh` with `separate-local` and `separate-refresh`. With both methods on one class, 16 trials changed only on 2.5.0. On 2.4.21 the first read also initialized the enum from the other method's omitted default. One trial survived and one failed compilation (80 K2 launches in 299 s).

Moving the second method to its own class in `3c481976` exposed **nine distinct sites**. Both inputs caught seven. Only source caught slot 998 and only replacement caught 1900. The first read now misses the expected `[EAST, WEST]` under mutation, despite reading the correct empty and omitted values later. Sixteen repeated changes, one survivor and one compiler error took 128 launches in 418 s. REPORT and STRICT passed with optimization on and off on both K2s (81 s).

- Add `schedule-policy`, `rescue-defaults`, `rescue-members` and `orders-flags` on both sides of the preceding 138-site comparison, then both `separate-` runs on the second side. The last three baseline runs cost 24 further launches in 127 s with eight survivors and four compiler errors.
- On 146 shared sites the replay retained 34, added **38** and left 74 uncredited. The tenth increase beyond 28 is an existing `offer-page` detection newly paired with a baseline. Another 23 detections on 31 sites have no earlier pair. The four-input schedule retained a witness at all 95 detected sites across 20 profiles.
- Add both `rescue-` and both `separate-` runs to the earlier 33 for the unchanged-method comparison. All 63 tested sites now have witnesses. The four original observations still survive. Neither pilots nor the 1,408 pending sites establish current acceptance.

### Format 51 providers and binary factories

Use the [8ce3d55d selections](experiments.md#additional-selections-on-macos-arm64). Compare the four `new-` pilots with format 50 `provider-{local,generic,settings,print,partitions}`, `offer-ordered`, `billing-add`, `fields-scanned`, `repeat-generic50` and `repeat-member50`. Of 226 new or changed positions, 189 had paired coverage. The 49 tested yielded 25 witnesses. Five unchanged witnesses reproduced, 34 still need their controls. The 74 trials produced 30 changed values, 19 survivors, 17 compiler errors and eight application errors (248 K2 launches in 751 s).

- Against `new-print` and `orders-together`, splitting declarations into separate files added one witness on 19 shared positions, retained nine and lost two. One other detection had no earlier pair. Keep the original file. The two extra runs used 94 launches in 372 s.
- Compare both earlier `jvm-factories-` selections with `jvm-factories-after`. On 21 paired positions, `af6e217f` retained 18 warning changes and exposed two survivors that constructed `Fork` despite its competing private default constructor. An application error in both arms stayed uncredited. The earlier and new tests used 88 and 94 launches in 391 and 357 s. Both optimization settings passed REPORT and STRICT on both K2s in 61 s.
- Both constructor detections were known via `creation-full` on `33c60d07`. Slot 2762 here maps to the `LiteralAnalyzer.analyze` omission in that historical four-input schedule. The revised first choice catches it without changing historical credit.

### Inherited arguments and method order

Use the [format 51 selections](experiments.md#additional-selections-on-macos-arm64). Compare each `kotlin-relays` run with the following `erased-gauges` run. The same method signature advertises Int, but Full passes Byte and Short unchanged through an erased parameter. A default must read the box last written by a named setter.

- At `8ce3d55d` both K2s incorrectly widened values through both interfaces. The class path agreed with Full. At `d710e0de`, `terminal-input` exposed two prior survivors and one previously unpaired case. Seven shared sites survived. Of four baseline-only trials three survived and one failed compilation. These runs took 70 K2 launches in 369 s.
- At `ee73e17c` compare both `order-` pilots with `separate-local` and `separate-refresh`. All 16 paired observations at nine unchanged sites reproduced, with one compiler error and one survivor elsewhere in those trials. The repeats took 128 launches in 794 s.
- At `5bb30838` all 4,711 positions match `ee73e17c` but the runtime classpath changed. The new `InheritedDeclaration.invocationTarget` body yielded three paired value changes, two previously surviving and one previously unpaired. Its fourth mutation failed compilation in both arms. Four erasure checks survived. The runs used 54 launches in 183 s. REPORT and STRICT passed with optimizations on and off at both invocation revisions in 29 s and 21 s respectively. Keep the two inventories separate.

### Generic signature routing and Lite exports

Use the [8ce3d55d selections](experiments.md#additional-selections-on-macos-arm64). Compare the four `token-` pilots with the same set replacing `token-definite` by `new-generic`. On 19 shared positions there were six gains, three retained and ten uncredited. The 15 positions shared without the suite gave the same nine witnesses.

- The four earlier runs used 122 K2 launches in 627 s. The suite yielded seven application failures, two compiler failures and one survivor. Reviewing all five profiles before and after `ca661664` reduced omissions among 19 known witnesses from five to zero. At each omission `GenericTokens.signatureToken` needed the frozen provider. All nine tested generic witnesses reproduced the same public observations on `5bb30838` (58 launches in 217 s). Five other trials survived and one failed compilation.
- At `5bb30838` compare `lite-earlier` with `lite-functions` on the adapter plan. The public function list exposed four survivors despite unchanged facade results. Slot 1471 returned no public functions and 1845 exposed internal and private ones. Four earlier detections remained, five survived and four failed compilation. The runs used 50 and 58 launches in 145 and 185 s. REPORT and STRICT passed with optimization on and off on both K2s for both original Lite inputs and the revised facade (63 s).
- Two discarded variants illustrate limits. Adding subtype discovery to argument reads gained one and lost one on 12 positions (92 launches in 561 s). Replacing a binary library while omitting a type nested in a secondary constructor parameter added nothing on 13 shared positions (116 launches in 491 s). Seven applications failed loading the missing class.

### Single and collection results

Use the [5bb30838 selections](experiments.md#additional-selections-on-macos-arm64). Put the first four `jobs-` runs on both sides, then add `jobs-full` on the second side. On 32 common positions the replay gained five, retained 19 and left eight uncredited. The four-input planner retained a witness at all 24. Replacing the earlier inputs would have lost three on 30 shared positions.

- The original controls took 136 K2 launches in 480 s with reuse for `jobs-react`. The new test recorded 12 value changes, nine public warning changes and nine survivors (112 launches in 359 s). REPORT and STRICT passed with optimization on and off on both K2s (34 s).
- Returning a list instead of the selected constructor, returning single functions or properties instead of collections and nesting lists of supertypes exposed four changes. Unexpected fallback warnings for both parent queries exposed the fifth. Keeping the ordinary fallback available let ten more programs finish than in a standalone variant (90 launches in 301 s).

### Abstract superclass receiver precedence

On `5bb30838` put `terminal-now` and `joined-existing` on both sides. Add `joined-orders` on the second side. On 21 shared positions the replay gained **six** and retained three. The four-input planner preserved all nine. Twelve positions remain uncredited.

- The original method-owner test yielded eight survivors, three compiler errors and six disagreements (46 K2 launches in 144 s). All six disagreements became observable on both K2s through positional and named calls. A receiver implementing only the interface entered the body twice in interface-first order. With the abstract class first the receiver was correctly rejected.
- The other trials in `joined-orders` yielded three survivors, one compiler failure and two disagreements with compilation failing only on 2.5.0 (44 launches in 198 s). REPORT and STRICT passed with optimization on and off on both K2s in 19 s. The same interface-first regression appeared on the unmodified compiler before `ee73e17c`. Neither this regression nor the disagreements earn credit.
- An independent check of inherited Any methods against callable references and a separate data-class receiver yielded 25 survivors and one compiler failure on 26 paired sites (60 launches in 189 s). No new input retained for this shape.

### Checking earlier evidence on unchanged methods

Use [method comparison](incremental-score.md) with the original `33c60d07` campaign and all five `jobs-` runs, both `terminal-` runs at `5bb30838`, `token-recent` and both `joined-` runs. Of 1,424 previous witnesses, 14 retained a detector and 1,410 need replay. Thirteen original observation pairs repeated exactly.

- Of 16 first detections relative to the campaign, six had no paired input, seven had survived under another profile and three had only unconfirmed outcomes. The earlier 26 follow-ups had already covered five of the 16 via `packet-edges`. The remaining eleven are the five registry and six dispatch changes above. No historical credit changes.
- Adding the three `recheck-` runs at `5bb30838` used 258 launches in 1,567 s with frozen controls. All 31 `unindexed-members` and 23 `hierarchy` witnesses repeated exactly. `kotlin-relays` reproduced seven, returned different mutant values for three and had one application error at `InheritedTypes.bindings`. Across 78 checked positions, 74 repeated exactly, three retained changed observations and one lost its previous detector. The other 1,346 prior positions need controls.
- Compare `terminal-now`, `token-recent`, `jobs-full` and `joined-orders` at `5bb30838` with `revisit-gauge`, `revisit-token`, `revisit-job` and `revisit-couriers` at `b3864986`. All 39 public observation pairs reproduced (192 launches in 788 s). Eight additional erasure trials survived (16 launches in 60 s with reused controls). Substituting the four earlier `jobs-` runs for `jobs-full` and omitting both courier runs identified the same five first detections.

### Generic interface forwarding and receiver checks

Use the [b3864986 selections](experiments.md#additional-selections-on-macos-arm64). Compare `depot-existing` with that run plus `depot-checks`, then add `loads-handles`. The two new inputs detected **five distinct survivors on 24 shared sites**. All 11 earlier detections remained, seven sites only failed compilation, and one survived elsewhere after an application error. The four-input planner retained a detector for all 16.

- `binary-arguments` detected 11, missed six and failed compilation on seven (80 K2 launches in 417 s). `depot-routes` changed 13 values including **three new** entries into the sibling method. The method is available through the interface without compatibility bridges. Three applications failed when a valid receiver stopped working. Five compilations failed (76 launches in 332 s).
- `stock-levels` caught the same three and **two more** with ordinary getters and setters. The sibling's value changed from 3 to 4, with both a write and a read. The earlier failed calls remain failures. Of 11 paired trials, five failed compilation and one survived (40 launches in 180 s). Two binary-only positions lacked a paired input. REPORT and STRICT agreed with optimizations on and off on both K2s (27 s for calls and 32 s for properties).
- Recheck all five additions on `5bb30838` with `depot-precomp` and `loads-precomp` (36 launches in 175 s). Adding these and the two corresponding head runs to the 39 earlier checks reproduced **44** public observation pairs. All five forwarding sites had survived in the original `33c60d07` campaign.

### Getter, setter and property annotations

On [b3864986](experiments.md#additional-selections-on-macos-arm64) compare the five `store-` runs with the same runs plus `gates-phases`. The original inputs detected 14 positions (204 K2 launches in 913 s with reused controls). `gate-settings` changed four values. Two also changed with `mail-annotations`. The missing getter enum was **one addition on 36 shared positions**. Missing setter and setter parameter enums exposed one more position outside those 36. Thirteen survived (50 launches in 256 s). The four-input planner retained a detector for all 16. REPORT and STRICT agreed with optimizations on and off on both K2s (20 s).

On `5bb30838` the same two missing initialization patterns repeated. Three other trials survived and two failed compilation (26 launches in 144 s). The changed methods and positions belong to different inventories.

### Companion fields and copied annotations

On [b3864986](experiments.md#additional-selections-on-macos-arm64) compare the five `store-` pilots plus `gates-phases` with that set plus `station-visible`. Compare those seven with the full `5bb30838` plan using [method fingerprints](incremental-score.md).

- Of 71 positions in new or changed methods, 63 had paired trials. Seven reached only 2.5.0 under the `lookupJvmMethodAnnotations` guard at `AnnotationAccess.kt:171`. No test reached the missing-reader return at `MetadataGenerator.kt:151`. All 71 stay in the comparison.
- `station-labels` recorded 33 changed values, 18 survivors and 12 compiler errors (200 launches in 832 s). The union retained 16 and added **two** on 40 common positions, plus **20** on 23 positions without an earlier trial. The latter three uncredited attempts failed compilation. Four-input routing kept a detecting input for all 38 observations.
- The 33 changes include 13 in `annotationFields`, nine in `hasStaticAnnotations`, six in `needsAnnotationScan`, three in `emitFieldAnnotations` and two in `loadsEnum`. REPORT and STRICT passed with optimization on and off on both K2s on `b3864986` and `6c54511f` (36 and 22 s). On `5bb30838` both K2s initialized Store on the companion too early and missed initialization on enclosing owners.

### Concrete type arguments and supertype warnings

Use the [b3864986 selections](experiments.md#additional-selections-on-macos-arm64). Launch counts exclude reused controls.

- Compare `repeat-binding` and `repeat-broad` (52 launches in 198 s) with both plus `repeat-text` and `repeat-fixed` (52 in 328 s). On 15 common sites, six retained, **two added**, seven uncredited. The concrete subclass and its descendant both changed from String to String? in parameter and result types. The broader input had failed in the application and compiler respectively. Its other detections still matter. REPORT and STRICT passed in both optimization modes (42 s).
- `fixed-precomp` at `5bb30838` (14 launches in 60 s) recovered the missing `recheck-orders51` site. The new public pair repeated exactly on `b3864986`. The original application failure remains visible.
- Compare `emission-old` (20 launches in 100 s) with itself plus `emission-jobs` and `revisit-job-more` (42 in 195 s). Two warnings at `supertypes` and `superclasses` exposed **one** additional site in `ClassEmission.getEmittedByMembers`. All four earlier inputs survived there on `33c60d07`. Two other detections repeated. On 15 unmatched sites ten survived and five reports failed. `revisit-print` added nothing (eight survivors, six application errors, 38 launches in 185 s).
- For the unchanged-method comparison with `33c60d07`, use all 24 `b3864986` runs through `repeat-fixed`, including `replay-platform` (130 launches in 666 s). Of 1,424 previous detections, 58 were confirmed and 1,366 still need replay. Of 46 original profile comparisons, 17 repeated exactly, 28 changed only the mutant value and one failed as above. All 30 original `platform-types` detections still worked, including 26 with a changed mutant. Among 22 detections absent from the historical campaign, 12 had a survivor on another input, six had no paired input and four had other unconfirmed outcomes. Earlier pilot gains can overlap.

### Reference keys and inherited interface dispatch

Use the [macOS selections](experiments.md#additional-selections-on-macos-arm64) and the [incremental replay](incremental-score.md) with separate input pins.

- At `b3864986` compare `tickets-local` and `tickets-binary` (134 K2 launches in 482 s) with both plus `ticket-keys-now` (44 in 167 s). All 15 detections remained. Four survivors changed the public results for specialized overrides and an inner constructor. The other ten shared sites gave eight survivors and two compiler errors. REPORT and STRICT passed with both settings on both K2s in 32 s.
- At `ff944698` compare the six runs through `forward-bridges` (294 in 1,079 s) with all seven including `forward-bind` (74 in 208 s). Of 28 common sites, 12 retained, one added and 15 remained uncredited. Fully supplied `callBy` admitted a sibling receiver at slot 3266. Slot 3269 also changed but had no earlier pair. The new input alone gave five value changes, four survivors, 12 application errors and seven compiler errors. REPORT and STRICT passed in both settings on both K2s in 21 s.
- Together those seven inputs detected 14 of 30 changed positions. A separate prototype with inherited varargs and optional defaults reached the last position (`kotlinCall` line 172) but the application failed. Its one value change overlapped two existing inputs (40 launches in 146 s). No credit for the failure.
- At `6c54511f`, `forward-again` reproduced all five dispatch observations and `forward-depot` added none (106 in 340 s). Compare `ticket-keys-now`, `repeat-text`, `repeat-fixed`, `station-visible` and `revisit-job-more` on `b3864986` with the four `*-recheck` runs (72 in 295 s). All nine selected observations reproduced. The other 35 pairs still need replay.

### Bounded selection on changed methods

Use [incremental replay](incremental-score.md) at `93767a29` with `--suggest-pilots 2 48`. Start with the [24 b3864986 runs through repeat-fixed](experiments.md#additional-selections-on-macos-arm64) and the `33c60d07` base inventory. Add the two preceding pilots to the head evidence before each next selection. Times exclude recreating support and controls. Each group used 48 marked K2 passes.

| Inputs | Base evidence for selection | Confirmed changes | Other outcomes | K2 launches | Seconds |
| --- | --- | ---: | --- | ---: | ---: |
| `breadth-*` | Inventory only | 0 | 17 survivors, 6 compiler errors, 1 application error | 48 | 263 |
| `signals-platform-types`, `signals-unindexed-members` | Full campaign | 3 application, 6 REPORT | 6 survivors, 7 compiler errors, 2 application errors | 66 | 211 |
| `signals-next-*` | Full campaign | 6 application | 8 survivors, 7 compiler errors, 2 application errors, 1 version disagreement | 60 | 220 |
| `signals-third-*` | Full campaign | 8 application | 2 survivors, 8 compiler errors, 4 application errors, 2 version disagreements | 64 | 185 |
| `signals-four-*` | Full campaign | 0 | 12 survivors, 9 compiler errors, 3 application errors | 48 | 175 |

Raw replay raised the measured count from 50 to 73, retaining all 50. The four signals batches tried 96 pairs on 85 additional positions. Eleven repeats used another input. Three of the 23 additional IDs also had historical credit in changed methods. The third batch exposed six generic token declarations and two inherited argument descriptors. Of 1,485 positions, 184 were tested and 918 remained paired but untested. These sequential samples measure selection yield only.

With the `33c60d07` campaign and `c01ffd46` [frozen controls](incremental-score.md) alone, adding schedule awareness in `83a92ad7` reduced overlap with the hosted plan from 24 of 24 suggested pairs to zero. Reuse nine `signals-four-platform-types` results and run the 15 remaining pairs as `extra-*` (34 launches in 171 s). Two changed `generatePart` results, nine survivors, two compiler errors and two application errors. Both changed IDs had historical credit inside modified methods. With all 44 head pilots, 75 of 197 tested positions have evidence and 939 paired positions still await tests.

Separately, `planned-away-*` replays the 11 unchanged positions missing their original detector from the same plan. All 11 original public pairs repeated exactly (six application, five REPORT, 118 launches in 437 s including controls). Across all 44 pilots 69 of 1,424 previous detections have witnesses. No adjustment to the hosted schedule or its score.

Use the frozen `c01ffd46` schedule to avoid duplicate work. Before each pair of pilots, take the next 48 marked passes from `bounded_followups` using the intersection of profiles paired locally and on the host. Require matching compiler, sources, site tables and versions. Skip previously tried or scheduled pairs. Keep the two host ledgers separate. The [exact selections](experiments.md#additional-selections-on-macos-arm64) follow the 44 runs above and the two `prior-*` checks.

| Additional local pairs | New witnesses | Other outcomes | K2 launches | Seconds |
| --- | ---: | --- | ---: | ---: |
| `elsewhere-compatible` and `elsewhere-mail` | 3 | 12 survivors, 7 compiler errors, 1 application error, 1 disagreement | 54 | 288 |
| `elsewhere-marker-edges` and `elsewhere-print-registry` | 0 | 17 survivors, 6 compiler errors, 1 application error | 48 | 174 |
| `elsewhere-batch-fields` and `elsewhere-module` | 3 | 11 survivors, 10 compiler errors | 54 | 158 |
| `continue-erased-gauges` and `continue-mail-annotations` | 1 | 16 survivors, 5 compiler errors, 2 application errors | 50 | 144 |
| `continue-member-contract` and `continue-origin-queries` | 0 | 16 survivors, 7 compiler errors, 1 disagreement | 48 | 142 |

All 56 pilots together raised the count from 75 to **82** on 293 tested positions in changed methods. Another 849 were paired but untested. The seven additions cover the objectInstance warning, enum initialization for fields and methods, and two missing nested class lists. At `emitGetterAnnotations` slot 4535 both versions lost the getter annotation, but only 2.4.21 initialized the constructor enum. No credit for the disagreement.

After the [binary annotation and alternate input checks](#binary-annotation-values-and-visibility) and the last 24 unscheduled pairs, 67 pilots through `continue-origin-queries` (exclude the three ticket runs and all Lite plans) confirmed **91** distinct witnesses on 317 tested positions. Another 846 were paired but untested. Of 1,424 unchanged prior detections, 79 have witnesses and 1,345 await replay. For original inputs, 38 repeated exactly, 28 changed the mutant value and one remained inconclusive.

### Value-class parameters

At `6c54511f` compare `rates-old` and `rates-sales` (138 K2 launches in 595 s) with both plus `rates-checks` (94 in 395 s). On 36 shared positions two detections remained, six were added and 28 stayed uncredited. The new input alone gave six changes, 13 survivors, 13 compiler errors and five application errors. Four changes accepted the raw integer and initialized the class too early. Two lost the boxed zero on an erased call. REPORT and STRICT passed with enabled and disabled passes in 40 s. All six observations reproduced at `ea345321` (32 launches in 106 s).

### Receiver checks and unintended exceptions

With the [guarded fixtures](experiments.md#additional-selections-on-macos-arm64) from `f1b94664`, only deliberately invalid calls translate `IllegalArgumentException` to a rejection. A valid receiver that starts failing now terminates the application. This affects local pilots only. Historical archives and their scoring remain unchanged.

- At `ff944698`, repeat `forward-bind` as `forward-safe` (70 K2 launches in 192 s). Two of the five earlier changes became application errors. The three remaining changes still retain the addition on 28 shared positions and one newly reached witness. Four survivors, 14 application errors and seven compiler errors earned nothing. REPORT and STRICT passed with optimization on and off on both K2s in 22 s.
- At `63d2cb69`, compare the first five `entry-` runs (218 launches in 897 s) with those plus `entry-safe` (62 in 170 s). Eight witnesses retained, none added and 16 common positions uncredited. The new input had two value changes, 12 survivors, three compiler errors, seven application errors and one disagreement. Its mode checks passed in 20 s. The earlier `entry-stamp` and `again-stamp` pilots caught two unexpected rejections and are excluded from gains.
- In an exploratory generic array input all eight apparent differences depended on catching an unexpected rejection or a different exception. Repeating those eight with exact checks yielded eight application errors (24 launches in 65 s). Omit the input.

For [unchanged methods](incremental-score.md) compare `ticket-keys-now`, `repeat-text`, `repeat-fixed`, `station-visible`, `revisit-job-more` and the four `signals-` runs through `signals-next-platform-types` on `b3864986` with the first seven `again-` runs at `ea345321` (302 launches in 986 s). All 52 application and seven REPORT observations reproduced. Seven IDs moved.

### Receiver, member-group and inherited binder checks

Use the [macOS selections](experiments.md#additional-selections-on-macos-arm64) with the listed fixture revisions. Times include support and controls once per input.

- At `63d2cb69`, use the first five `entry-` runs plus `entry-safe`, then replace `entry-couriers` with `entry-services` (50 launches in 204 s). On 27 shared sites eight detections remain, one is added and 18 stay uncredited. The derived interface wrongly accepted an unrelated receiver for equality. The new input gave two changes, 13 survivors and two errors each in compilation and application. `entry-services-prior` preserved all five earlier `revisit-couriers` observations from `b3864986` before the added equality suffix (20 launches in 97 s). Mode checks passed in 29 s.
- At `ea345321` compare the three earlier `shelf-` inputs (92 launches in 347 s with reused controls for the last two) against all four. On 27 common sites five retained, **seven added**, 15 uncredited. Five additions lost warnings in `coversMembers` and two in property or method support. `shelf-read` alone (90 in 362 s) had 13 REPORT changes including four at newly paired sites, 12 survivors and two compiler errors. REPORT and STRICT each flagged the same five calls with passes enabled and six with passes disabled on both K2s (30 s).
- On the same inventory `bills-masks` reached four of ten inherited argument sites and detected none (18 in 74 s). `bills-wide` reached all ten (40 in 213 s). **All four shared sites** and two newly paired sites passed null instead of zero into the first parameter and its dependent copy. One compilation and three applications failed. REPORT and STRICT each flagged six calls in both modes on both K2s (35 s). The hash comparison distinguishes null and zero. The [separate regression](../../docs/compiler-mutation-progress.md#generic-owner-regressions) checks the wrapper representation.

### Historical retests and Lite application getters

Use the [macOS selections](experiments.md#additional-selections-on-macos-arm64) on `b3864986`. Compare each pair of input sets with its own full plan. The Lite runs have additional adapter classpaths.

- `prior-creator` and `prior-inherited` reproduced a creation result and an inherited property warning (20 K2 launches in 82 s). The second also had a factory witness. Together with `planned-away-*`, these cover the ten omissions in the [combined history](incremental-score.md#check-all-earlier-detectors).
- At the four `ReflectionRecognizer.surface` positions where earlier detectors had failed on `33c60d07`, `replay-owned` again gave four report errors (18 in 46 s). `replay-product` detected all four via additional public calls and unsupported warnings (26 in 70 s). Three overlap the earlier product experiment. The hosted schedule includes this input on all four.
- Compare both `replay-shadow*` runs (28 in 75 s) with both `lite-owners-final*` runs (34 in 92 s). All ten paired positions in `belongsTo` were tested. The CharSequence overload had four compiler errors, three invalid reports and three survivors. The same-package companion getter exposed **three changes**, including both remaining historical errors. Its two side effects disappeared and a non-null companion replaced the first null. The other seven produced one compiler error, three invalid reports and three survivors. REPORT and STRICT each accepted the two library conversions with optimizations on and off on both K2s (20 s). Keep the original errors. These are alternate witnesses on another plan.

### Reified property shape

On `ea345321` compare `shapes-prior`, `shapes-ordinary` and `shapes-access` (68 launches in 302 s) with the first two plus `shapes-reified` and `shapes-history` (56 in 232 s). Three detections retained, **one added** and seven uncredited across 11 common positions. A property type parameter lost its reified flag and the extension property warning disappeared. All four other positions had earlier detections on `33c60d07` with the same public values. `shapes-token` (28 in 122 s) reproduced the same eight trial outcomes before checking all 17 call sites. Six survived, one failed compilation. REPORT and STRICT each flagged eight operations in both modes on both K2s (38 s).

### Binary annotation values and visibility

On `ea345321` compare the [three earlier header inputs](experiments.md#additional-selections-on-macos-arm64) (114 K2 launches in 377 s) with those inputs plus `headers-lookup` and `headers-getters` (80 in 250 s). On 37 shared positions, **one added**, seven retained, 22 survivors, six compiler errors and one application error. At `MemberGenerator.optionalValue` all nine annotation lookups returned the constructor's `[start=long]` value. Both `abstract` and the suite survived the corresponding position at `33c60d07`. REPORT and STRICT each flagged 13 of 18 operations in both modes on both K2s (27 s).

On the `b3864986` compiler, the three `getters-*` runs (48 launches in 151 s) supplement `elsewhere-mail`. Two getter losses with inconsistent enum initialization across K2s produced matching changes under **both** `member-contract` and `column-labels`. One compiler and one application failure remained. Compare the three earlier `binary-arguments` runs with `signals-archived` and `signals-transfers` (72 in 188 s). Seven `argumentDescriptor` changes previously gave four compiler failures and three disagreements. Five changed array types in archived annotations and all seven changed class literals in `transfers`, including `Integer[][]` becoming `int`. All seven control and mutant values repeated at `ea345321` in `shift-transfers` (38 in 101 s).

Separately, `lineage-old` on `ea345321` returned ten survivors and seven disagreements across Kotlin and Java inheritance (44 launches in 117 s). Kotlin-only, mixed and literal receiver prototypes reached four, four and 14 of those 17 sites respectively. All survived (78 in 210 s). No equivalence conclusion.

### Alternate detectors and planner comparison

Use [the history review](incremental-score.md#check-all-earlier-detectors) with priorities at `895b5611` and the original frozen controls. At `33c60d07` the planner replaced inputs at 386 positions, reordered 87 and restored 28 earlier detectors. No prior detector or credited head input was displaced. At `c01ffd46` it replaced 55, reordered 13 and neither restored nor displaced any earlier detector. Only profiles present at dispatch participate.

- At `b3864986` the four `repeat-*-priority` runs (84 launches in 238 s) and `prior-creator` showed that substituting `jvm-factories` for `creation-full` retained all 11 detections in the comparison. Two other profiles survived at the omitted `LiteralAnalyzer.analyze` position.
- On the separate Lite plan, `prior-facade` survived both file selection mutations (12 in 29 s). The exported names in `repeat-facade` detected both (16 in 38 s), repeating the earlier fixture result. Neither change alters the dispatch plan.

### Factory and member specialization

Compare [the pinned selections](experiments.md#additional-selections-on-macos-arm64) with a four-input [routing review](incremental-score.md#check-all-earlier-detectors). No new profile or change to the trial budget.

- At `ea345321` compare `query-links` (38 K2 launches in 99 s) with itself plus `query-factories` and `live-retained` (84 in 204 s). **Two added on 14 shared positions**. Seven other `factory-keys` and seven other `replacement` trials survived. Among the 12 uncredited shared sites, nine survived, two had application errors and one a compiler error. A Full-backed prototype with excluded children had eight survivors and an application error (56 in 135 s).
- At `b3864986` compare `live-previous-rows` and both `live-earlier-*` runs (66 in 203 s) with `live-previous-rows`, `repeat-factory-stability` and `repeat-live-parents` (114 additional launches in 273 s). Nine retained, **the same two added**, two survivors. The displaced inputs `binary-arguments` and `commands` survived. One detection added three public constructor warnings. The other returned three stale `remote` lists and omitted the new `getRemote` method. Both positions had application failures under `links` at `33c60d07`.
- At `f0621d21` add `factory-keys` after existing stability preferences and try `replacement` on guarded members. Compared with `895b5611` this substitutes one input at each of two sites on both frozen plans. It displaces no historical detector and none of the 1,641 previous head detections on `33c60d07`. Giving factory keys exclusive priority instead displaced four. Keep the existing member preferences.

For the [incremental comparison](incremental-score.md) with the original `33c60d07` campaign, take all 77 non-adapter `b3864986` selections through `repeat-live-parents`. The 227 distinct pilot witnesses comprise 91 changed positions, 103 earlier detections and 33 other unchanged positions. Those 33 include 20 previous survivors, seven previous failures or inconclusive results and six without paired coverage. Earlier follow-ups can overlap. Of 1,485 changed positions, 354 were tested and 811 more paired positions remain untested. The comparison with the first 31 `ea345321` runs through `live-retained` matched 226 of the 227 positions and reproduced 72 public observations at 70 of them, including both new query checks. The other 156 need replay.

### Optional signatures and projections

At `b3864986`, `optional-present` changed library annotations while retaining the signature classes. All 34 trials survived (154 launches in 424 s). An experimental replacement deleting a classifier in four secondary constructors gave 11 application errors and a survivor on 12 positions (66 in 161 s). Method enumeration with that dependency also produced extra runtime warnings on clean 2.4.21. Do not ignore these warnings. `mapped-projections` had 18 survivors, four compiler errors, two application errors and one disagreement on 25 positions (60 K2 launches in 187 s). No gains.

### Defensive annotation reads

The [array-roles selections](experiments.md#additional-selections-on-macos-arm64) at `ea345321` change a returned string array before reading the annotation again. Missing copies exposed `[changed, age]` instead of `[name, age]`. Pin the JVM class-array getter signature separately. Both K2s reported nine calls with six warnings and matching STRICT sites with optimizations enabled and disabled.

- Compare the first three `copy-` runs (138 K2 launches in 451 s with shared controls) with `copy-references` (140 in 486 s). Keep `copy-market` (20 in 62 s) on both sides. Of **44 shared positions**, 24 detections remain, one is added and 19 stay uncredited. The new input alone had 22 value changes, 10 survivors, 11 application errors and one invalid report. The three historical enum-initialization detections now depend on `market-local` here. All three are scheduled there at `c01ffd46`.
- At `6c54511f` and `b3864986` all three getter observations repeated (20 launches each in 74 s each). Count the new copy detection once. Independent replays use each selection's full plan.
- Rejected two combinations. Adding an integer array to the ABI input gained two detections but lost both getter signature detections to compiler errors (140 launches in 433 s). Adding primitive arrays to `annotation-keys` gained one and lost a rendering detection for the same reason (82 launches in 252 s before, 84 in 292 s after). Neither contributes evidence for the selected fixtures.

### Projected keys and primitive annotations

On `ea345321` replay the [selected pairs](experiments.md#additional-selections-on-macos-arm64) with both K2s. Enabled and disabled STRICT matched the public warnings for both fixtures. Independent replay confirmed the following changes.

- Keep `class-queries` (42 K2 launches in 175 s) and add `projected-keys` (42 in 120 s). Of 14 shared positions, two detections remained, two were added and ten were uncredited. The latter input had six survivors, five compiler errors and one invalid report. Both new detections lost the specific receiver warning for an erased classifier. The star projections still matched `typeOf` as keys. Across nine historical positions, the two inputs covered six and seven respectively and all nine together (60 more launches in 176 s). Their controls and warnings complement one another.
- Keep `copy-old-keys` (82 in 252 s), compare `copy-standard` and `histogram-base` (26 more in 89 s) with `histogram-probe` (50 in 144 s). Fourteen of 29 remained detected, two were added and 13 uncredited. The new input had four value changes, two survivors, eight compiler errors and three application errors. Writing to returned arrays exposed `[3, -1]` and positive zero in later reads and broke map lookup. A separate mutation changed only the spelling check.
- On `b3864986` and `6c54511f` the two warnings and all four histogram value changes repeated, with 42 launches per revision in 115 and 113 s. At `b3864986`, `class-queries` separately retained both literal detections and both earlier receiver detections (30 in 96 s). The other two trials gave a survivor and a report error. These pilots do not add to a hosted score.

### Class modifiers and ordered parents

Use the [macOS selections](experiments.md#additional-selections-on-macos-arm64) on `b3864986`. Run each comparison with `compiler_pilot_deltas.py` on one plan. The Lite adapter changes the classpath digest.

- Combining `lite` with `lite-parents` retained 27 detections, **added ten on 44 shared positions** and detected both newly reached positions. Keep the two separate. Extending the original fixture in place had lost two diagnostics to compiler errors. With the new profile alone, adding the data class flag kept all 14 previous detections and added three on 24 common positions. Six survived and one failed compilation. The original, ordered-parent and final selections including the narrow checks used 150, 84 and 90 K2 launches in 404, 260 and 293 s.
- The nine initial application changes repeated on `6c54511f` and `ea345321` (44 launches each in 114 and 172 s). All 12 final changes repeated on `ea345321` (56 in 186 s). Both modes reported four warnings on both K2s. Five parent observations overlap older hierarchy tests. Two of the three data flag gains also have a class-query witness.
- Without adapters, replace `class-flags-service` and `class-flags-abi` with `keep-replacement`, retaining `class-flags-old`. Three retained, three added on nine shared positions, three left. The four pilots used 132 launches in 363 s including reused controls. The replacement produced stale names or missed invocations on both revisions (40 more in 86 s on `ea345321`).
- With adapters, compare `flags-three-prior` with `flags-three-after` at a fixed three focused inputs, **without the suite**. Both planned 29 pairs across ten class modifiers. The original order detected four in 24 trials (134 K2 launches including support in 414 s). The new order kept those four and **added six** in 12 trials (118 in 297 s). Lite supplied seven, replacement three. The two remaining trials survived. These results overlap the preceding comparisons. The proposed four-input schedule including the suite keeps a measured witness on each position when combining the hosted pairing with the new Lite coverage. It is a forecast only.

### Two annotation batches

On `b3864986` compare `chart-previous` (42 K2 launches in 124 s) with itself plus `chart-parents` (80 more in 197 s). One detection retained on 16 shared positions. Of two sites without paired coverage across all 167 hosted inputs, one survived. The other removed **both annotation lists** even though the default enum still initialized. The new input had 11 survivors and six compiler errors overall. Both new positions repeated on `ea345321` (28 in 62 s). REPORT and STRICT each flagged the dynamic read with both optimization settings on both K2s (36 s per revision). Putting both arrays on a single annotation lost the two new positions (24 launches in 71 s).

### Public member selections and abstract constructors

Use the [macOS selections](experiments.md#additional-selections-on-macos-arm64) on `b3864986`. Each difference must also reproduce with the plain mutant on both K2s. Check the complete value and public warnings with optional passes enabled and disabled.

- Keep `menu-previous` (58 K2 launches in 153 s) and add `menu-linked` (76 in 185 s). **Ten additions on 20 positions**, four retained, six uncredited. The frozen custom adapter compares exact names and distinguishes an unavailable group from a known empty list. A private reified method or extension limits its owner. An annotated public member must remain visible through the child. Adding the two private annotations retained all 11 detections from `menu-choice` (72 in 178 s) and exposed two more. `local-rows` alone detected one change in the constructor count. All 13 registry changes reproduced on `ea345321` (76 in 182 s).
- Compare `abstract-was` (44 in 119 s) with `abstract-reviewed` (46 in 125 s). The required constructor kept its rejection but the class gained the data modifier. **One addition on ten**, two retained, one compiler error and six changed exceptions without credit. All three detections repeated on `ea345321` (24 in 66 s), where a fourth value change again failed the exception check.

### Off-schedule signature checks

The eight `extra18-*` selections on `b3864986` tried 71 pairs outside the four-input schedule at `c01ffd46`. Reusing verified controls cost 170 additional K2 launches in 503 s. There were 42 survivals, 21 compiler errors, four application errors and three paired value changes. The remaining trial was a **blocking harness error**. On both K2s the marked `archived-annotations` trial at `AnnotationFactory.annotationFactory` printed 14 warnings before its application response. Preserve the logs and failed merge, with zero credit. The hosted schedule chose other inputs for that site.

All three changes concerned enum initialization under dependency replacement. They repeated on `ea345321` (42 launches in 97 s). On `b3864986`, both `sig-was-*` inputs survived all three, but `signature-shelf` detected them. Compare it with `extra18-published-types` plus `signature-replaced`. Across 18 shared positions the replacement retained 11 detections, gained none and lost one to a version disagreement. Six remained uncredited. Keep `shelf` in the four-input schedule. These four follow-up selections used 164 additional launches in 437 s.

### Inherited visibility and provider results

On `b3864986` compare the [listed pilots](experiments.md#additional-selections-on-macos-arm64) with the full 4,741-site plan. The launch counts below include Kotlin support and caller compilation. Reused controls count once.

- Adding primary and secondary constructors with and without a known primary to `menu-linked` retained 13 detections. Five sites that survived `factory-bare` (10 K2 launches in 26 s) changed the constructor list or lost its completeness flag in `factory-rows` (96 in 243 s). Six survived and one failed compilation. All 18 changes repeated at `ea345321` (96 in 236 s).
- Keep `toolbar-previous` (78 in 199 s) and `factory-rows` as the comparison for `factory-menus`. A public Kotlin override, a Java namesake and a second inherited hop must retain different function and property groups. **Four additions on 53 sites** at `MetadataGenerator.kt:317` and `IndexScope.kt:132,138`, 19 retained and 30 uncredited.
- On 15 other sites, `rows-prior`, `rows-visible` and `rows-binary` detected none (60 in 161 s). On the first 13, `rows-bare` detected four and `rows-covered` six (72 in 175 s). With a mutable inherited property, `rows-published` detected eight on 15, including two more setter changes at `MetadataGenerator.kt:330`. Five compiler errors and two survivals remain.
- For the union, use `menu-previous`, `factory-bare`, `toolbar-previous`, `rows-prior`, `rows-visible` and `rows-binary` before. Replace only `factory-bare` and `rows-prior` with `factory-menus` and `rows-published` after. **27 added, five retained, 36 uncredited on 68 distinct shared sites**. This includes the earlier ten menu gains. The final registry alone detected 31 (210 in 551 s), with 15 compiler errors, 15 survivals and seven version disagreements. `menus-published` and `menus-published-rows` at `ea345321` matched all 31 public value pairs (210 in 505 s). REPORT and STRICT remained clean with enabled and disabled passes at both revisions.
- Separately compare the three inputs in `labels-keys`, `labels-admissions` and `labels-unfiltered` (42 in 131 s including two order checks) with `labels-registered` (18 in 50 s). Four of five common positions in `IndexGenerator.annotationNames` dropped classes, objects or functions from annotation-filtered discovery despite successful unfiltered discovery. One compiler error. The four changes repeated at `ea345321` in `labels-live` (28 in 72 s). Route the existing `print-registry` input first.

### Unused member and field completeness

Four boolean return flips at `b3864986` have no effect on ordinary plugin output in either payload. Keep them in the denominator, including slot 3658 which the hosted inputs never reached. Inspect both payloads with the campaign JAR.

```bash
work=$(mktemp -d)
for version in 2.4.21 2.5.0; do
  for name in MemberCoverage MetadataGenerator; do
    path=META-INF/kotlin/plugin/io.heapy.reflekt/versions/$version/io/heapy/reflekt/plugin/generation
    unzip -p "$jar" "$path/$name.class" >"$work/$name.class"
    javap -p -c -v "$work/$name.class" >"$work/$version-$name.txt"
  done
done
```

The only caller of `MemberCoverage.record` (3133) returns its boolean unchanged from the member callback (4590). Both field callback returns (163, 3658) have the same consumer. All row effects precede the flip. In `emitRows$lambda$1`, both branches reach the increment at 101. Only the private completeness accumulator can differ. Its sole read returns from `emitRows`. Field and member callers discard it at offsets 105 and 142. In contrast, the constructor caller stores it at 43 and branches at 47. The two constructor completeness changes at 2677 and 3578 were detected. Consider separating side-effect-only iteration from constructor aggregation.

### Member order and context properties

Use the [macOS selections](experiments.md#additional-selections-on-macos-arm64) on `b3864986`. The reader compares the complete ordered member names plus exact signatures including visibility, parameter kinds, names, nullability, defaults and suspension. Full 2.5 sometimes swaps a same-name function and property in `members`. Use Full's `declaredMembers` order within that group and still require the complete multiset.

- All three ordering changes survived `labels-unfiltered` plus `screen-prior`, `screen-grants` and `screen-access` (30 more K2 launches in 96 s). The initial `screen-labels` caught all three (24 in 59 s). `screen-published` repeated them at `ea345321` (24 in 56 s). The other 26 positions in `screen-signatures` had 25 survivals and one compiler error (52 more in 147 s). The initial reader failed six of 36 runtime checks so rely on the fixed variant below.
- `screen-keys` retained all three and detected four more on 29 shared positions (84 in 209 s). Named and anonymous context parameters on private, mutable and extension properties exposed missing property and member listings. Twenty survived, one failed compilation and one failed at runtime. `screen-keys-current` reproduced all seven public changes on the 24 shared IDs at `ea345321` (74 in 184 s). Both REPORT and STRICT controls passed on both K2s with optional passes enabled and disabled.
- `screen-modifiers` caught 15 more changes on 35 other positions (100 additional launches in 256 s). The remaining 18 survivals and two compiler errors earn nothing. All 15 also appeared in `screen-bindings` (88 in 232 s), which caught three changes missed by the reader. Retain the original input. `screen-access-current` repeated all 15 application changes at `ea345321` (72 additional launches in 191 s).
- Run `--runtime-java` on Liberica 17.0.21.1+5, 21.0.13.1+5 and 25.0.5.1+5. To reproduce the earlier failure, use the two checker scripts from `8a64bc3d` with the `7344e791` reader on the original compiler. Both indexed modes differed on JDK 17 from JARs and JDK 21 from both layouts, all on 2.5.0. With `cb217e39` all 72 checks passed across the two revisions (34 and 33 s). All 108 checks of projections, dependency replacement and the menu registry passed on the newer revision (28, 42 and 29 s). No score.

### New paired inputs at c01ffd46

Restrict the full replay to 448 sites with no paired input. Match the complete inventory, compiler and method fingerprints to the local `b3864986` plan. Independently replay `station-visible`, `chart-parents`, `bills-inventory` and `projected-reports`. Their controls newly paired **24 different positions**, with **17 reproducible public changes** on the first input available in that order. The other seven had two compiler errors, three application errors, one invalid report and one survival. `gates-remaining` survived the companion case that failed compilation. The invalid negative fallback count repeated in `projected-reports-current` on `ea345321`. Each of these three single-position pilots reused controls for two K2 launches in 10 s.

Of ten `bills-inventory` positions (40 launches in 104 s), the four previously paired ones all survived `masks-inventory` (18 in 49 s) and changed under inherited suspend defaults. Two of the six newly paired ones also changed, already included in the 17. See the earlier bill checks for overlapping IDs across revisions. Preserve the full denominator. No transfer of local results to hosted acceptance.

### Access flags and caller initialization

Use [the updated macOS lists](experiments.md#additional-selections-on-macos-arm64) with the same base as [the 124-site comparison](campaign-history.md#follow-ups-to-c01ffd46). Add the eight pilots from `head-access21` through `order-fallback22` as ordinary head pilots. Of three additional responses, the raw binding at 2685 was already observed by `text-relays`. Only 4703 and 2599 are new. Both were untried and survived the four hosted inputs.

- `head-access21` and `head-functions21` used 20 more K2 launches in 50 s. Private properties, accessors and a setter became protected. Two survived, five failed compilation and one failed execution. `modifier-views21` added four survivals and six compiler errors (20 more in 45 s). Of the 13 positions, 12 mapped to `ea345321`. `access-live21` repeated the visibility change with seven compiler errors and four survivals (34 in 72 s).
- `mail-report21` exposed method and constructor enum initialization before the first annotation read (30 more launches in 76 s). `mail-flags21` repeated this and the earlier `elsewhere-mail` observation on `ea345321` (42 in 111 s). Each had five survivals, six compiler errors, one application error and one version disagreement. Both application changes repeated exactly across the line shift.
- `raw-initial21` (62 in 157 s) had 11 survivals, 13 compiler errors and one disagreement besides the overlap. `java-order21` (48 in 131 s) repeated two prior changes with 13 survivals and two application errors. `enum-was21` repeated nine and missed seven (58 in 162 s).
- Recheck `eed3c7c3` with [the frozen dispatch](incremental-score.md#check-all-earlier-detectors) and `--compare-routing`. Seven historical input choices restored, no historical or credited site lost its detector. Two hash checks, one literal factory, two class initialization and two companion choices also work on `ea345321` (`copy-bins` and the three `repeat-*` pilots, 40 further launches in 97 s).
- In a separate simulation, keep the old paired inputs and add the paired rows of the 19 extra profiles with matching local controls. Omit `dispatch-orders` and `stamp-methods` from this estimate because the older compiler failed their controls. Call `plan_inputs` at four, sorted with suite last. All 126 local changes have a scheduled detector. Six hosted sites switch detectors. Replayed alternatives include `station-labels`, `class-queries` and `shelf-views` (`order-fallback22`, 14 launches in 35 s). This mixes control hosts and cannot certify a dispatch.

### Property annotation defaults

At `b3864986` compare `enum-was21` with `ticket-final22` using [the same 16 sites](experiments.md#additional-selections-on-macos-arm64). A class header read can initialize every default before the generated value is read. Three class-only variations changed emitted code without recovering any lost behavior (102 K2 launches in 284 s). Reading a property separately exposed the missing `NORMAL` and `RUSH` initializations with the explicit nested array still empty. An exploratory property run recovered all seven and retained nine. On 24 further sites, 19 survived and five failed compilation (120 launches in 324 s overall).

With the exact two-call REPORT contract, `ticket-final22` (72 in 205 s) retained all nine hosted changes and recovered the seven lost `mayOmitEnum` detections. No other input had detected those seven at `c01ffd46`. The updated input kept its paired coverage and reached 81 more positions already covered by other inputs. `ticket-current22` at `ea345321` reproduced all 16 application differences exactly (72 in 198 s). Both REPORT and STRICT modes passed with optional passes enabled and disabled, including 72 JDK 17/21/25 runtime checks across both revisions.

### JVM static property calls

Compare [the pinned selections](experiments.md#additional-selections-on-macos-arm64) for `gates-phases` and `gates-unread22` against `gates-turn22` at `b3864986`. A static setter on an object must initialize its property group before entering the body. The companion and ordinary object wait for the annotation read.

- `gates-unread22` added five survivals (10 more K2 launches in 34 s). On nine shared positions, the extension kept the four prior changes and caught all five survivors. One of those five was already detected by `mail-annotations`. The updated input also caught 1347, formerly reached only by `serialization` on both K2s. Net **five distinct additions** against the 133 earlier follow-ups.
- `gates-turn22` and `gates-turn-now22` reproduced the ten application differences exactly (48 launches each in 159 and 144 s). Both modes and both policies passed, with 72 runtime checks across JDK 17/21/25. The four-input planner selects this profile on each new detection.
- The standalone property probe found six changes on 19 paired sites (58 launches in 166 s). Combining properties with `static-orders` lost three method detections to application errors on both revisions. Keep those inputs separate. `orders-initial22` retained all seven hosted method detections and repeated 2599 with three survivals (46 in 141 s). Each discarded variant had nine changes, two survivals, three application errors and one compiler error (56 in 185 s). No credit for failures.

### Typed constructor checks

At `b3864986` compare `ticket-sales-old22` and `ticket-sign-old23` (40 K2 launches in 98 s with reused controls) with `turnstile23`. Preserve the original purchase, numeric widening and invalid moves. Separate a rejected value from the first successful construction, including the class initializer and body.

- The earlier input detected two, survived nine and failed execution three times. On those 14 positions the new input retained both and detected four more. Eleven additional positions reached by the new input all changed. On both revisions there were 17 confirmed changes, five survivors and three application errors. `turnstile23` and `turnstile-now23` each used 92 launches in 235 and 271 s. All 17 public responses repeated exactly across revisions, plus 72 clean runtime checks on JDK 17/21/25 with optimizations enabled and disabled.
- Against `c01ffd46` these are **15 distinct additions**, eight previously exhausted, six with untried pairs and one previously unreached. Four overlap earlier `parcel-rates` detections on other revisions. All 15 are scheduled by the four-input planner with the new controls. A separate [nullable nested argument mismatch](regressions/README.md) affects the unmodified compiler. For that owner the positive control constructs directly after the invalid reflective call. No credit for the mismatch.

For [cross-host tracking](incremental-score.md#track-pilot-detections-across-hosts), use four comparisons against the same `c01ffd46` base. Keep the [two original groups](campaign-history.md#follow-ups-to-c01ffd46), the eight pilots from `head-access21` through `order-fallback22` and the group `ticket-final22 gates-turn22 turnstile23`. All 153 additional positions survived deduplication across 158 appearances. Reviewing the original merged archive against these leads retained exactly 1,953 campaign detections. Of the 153, 142 lacked a retry, one was partially tried and ten survived. The same profile name can refer to an earlier fixture.

### Constructor bounds and inherited Java arrays

Use the [paired lists](experiments.md#additional-selections-on-macos-arm64) at `b3864986` and `ea345321`. Each updated input passed its public REPORT and STRICT checks with optimizations on and off, plus 72 JDK 17/21/25 runtime checks across both revisions.

- `zones-old23` detected six changes in 23 trials of `parcel-rates` (15 survivors, two compiler errors, 66 K2 launches in 182 s). Passing a Boolean to constructors expecting `Number` or `T : CharSequence` distinguishes rejection before class initialization from rejection afterwards. A primitive parameter hid one difference in an application error. `kilograms23` retained six and added three. All nine repeated exactly at `kilograms-now23` with ten survivors, two compiler and two application errors (72 launches each in 217 and 201 s).
- Combine the two [earlier ticket selections](#typed-constructor-checks) and `zones-old23` against `turnstile23` and `kilograms23`. On 25 shared positions the pair kept eight changes and added 12, leaving five uncredited. One new position also changed. Against the 153 earlier leads the parcel checks add four, including two caught by the earlier parcel fixture.
- For `java-arrays`, compare `java-order21` plus `java-sign-old23` (28 more launches in 94 s) with `calendar23`. Previous results were three changes, 25 survivors and two application errors. An ordinary Kotlin parent returning lists of Java arrays recovered eight earlier projection differences (64 launches in 180 s). A generic parent recovered the other two (28 in 85 s). The combined test retained all three and detected **12 more** including two signature selection errors. One new position survived. `calendar23` and `calendar-now23` each recorded 15 changes, 14 survivors and two application errors (102 launches each in 326 and 310 s). All 15 responses repeated, including two where the site ID moved. The separate [inferred type mismatch](regressions/README.md) remains outside the score.

Add `kilograms23 calendar23` as a fifth [pilot comparison](incremental-score.md#track-pilot-detections-across-hosts) against `c01ffd46`. The 178 appearances reduce to 169 distinct uncredited positions. Rechecking the same merged archive kept 1,953 detections. Of the 169 leads, 146 lacked a retry, one was partially tried and 22 survived. All 27 missing historical detections now have paired follow-ups. Only a fresh full run can confirm retention under the four-input budget.

### Private annotations and retention

Use the [paired lists](experiments.md#additional-selections-on-macos-arm64) for `b3864986` and `ea345321`. REPORT and STRICT passed with and without optional optimizations. Across three profiles on both revisions, 216 JDK 17/21/25 runtime checks passed.

- `tag-previous23` detected 14 changes with six survivors and a compiler error (80 K2 launches in 200 s). Reading a private annotation from its own file kept all 14 and made four survivors emit unnecessary public warnings. Four newly reached positions survived. `tag-lookup23` plus `tag-others23` and `tag-now23` each detected 18 on 25 trials (96 launches each in 252 and 247 s). At `2e437f52`, schedule `local-rows` on private owners as well. This recovers three detections missed by the hosted order.
- In the four-input simulation the added coverage displaced `parent-rows` on a blocked inherited query. `tag-add23` and `tag-add-now23` both missed it. Each repeated two other warnings with three survivors and one compiler error (16 more launches each in 49 and 51 s). Retain `parent-rows` preference before the general ordering. All 20 responses repeated exactly across revisions.
- At `ee3c1baf` use `class-queries` to distinguish runtime and binary retention. `class-retention23` and `class-retention-now23` converted two previous failures into paired changes to the annotation list. Nine survived and one failed compilation (28 more launches each in 80 and 79 s). For annotation constructors, `layer-old23` and `layer-old-now23` caught three fallback changes with one survivor (26 launches each in 59 and 69 s). One overlaps `local-rows`. A standalone class-literal prototype repeated the same three changes with 11 survivors, four compiler and two application errors (58 launches in 145 s). Keep the existing fixtures.

Add two [pilot comparisons](incremental-score.md#track-pilot-detections-across-hosts) to the [first five](#constructor-bounds-and-inherited-java-arrays), one with `tag-lookup23 tag-others23` and one with `class-retention23 layer-old23`. Against the same `c01ffd46` archive, 192 appearances reduce to 180 leads. Of those, 154 lacked a retry, one was partially tried and 25 survived. The four-input simulation selects a witness for all 180 and retains a tested alternative for all six displaced hosted detectors. This estimate omits the two profiles with failing controls on the older compiler. It carries no acceptance credit.

### Projected varargs and Lite defaults

Replay the [macOS selections](experiments.md#additional-selections-on-macos-arm64) at `b3864986` and `ea345321`. The two inputs passed REPORT and STRICT with optimizations on and off, including 144 JDK 17, 21 and 25 runtime checks across both revisions.

- Combine `continue-erased-gauges revisit-gauge counter-erasure23` as the baseline. The last group added 21 survivors and one application and one compiler error (46 more K2 launches in 142 s). A prototype passing arrays of the erased supertype found one change, 15 survivors and ten application failures (62 launches, 162 s). Passing the projected array instead found six changes and nine survivors (50 launches, 131 s).
- `gauge-batches23` checks the component and length when an inherited vararg is omitted, with and without another default. Compare explicit arguments with Full. For omissions only, use direct Kotlin calls on the Full 2.5.0 side because of F15. On 28 common sites it retained three changes, added six and had 17 survivors, one compiler and one application failure. A newly reached site also changed. All ten repeated at `ea345321` (86 launches per revision, 240 / 252 s). The two `gauge-others` groups each had six survivors and five compiler errors (22 more launches, 64 / 55 s). Another 30 `nested-defaults` trials in `layer-check23` had 23 survivors, four compiler and three application errors (60 more launches, 149 s).
- Compare `parents-traits narrow-traits prior-price23` with `prices-final23`. All four earlier `prior-price` trials survived on each revision (eight more launches, 22 / 23 s). Unconditionally omitting the declared and inherited defaults retained 17 detections, added two, left three survivors and caused three application errors (96 launches per revision, 257 s each). Choosing valid arguments using Lite’s public `isOptional` flag distinguished the required override from the inherited default. The separate missing-argument check still requires rejection. This kept 17 earlier detections and added four, one among 21 common sites and three at previously unpaired Lite sites. Three survived and one application failed. All 21 changes repeated on the newer revision (100 launches each, 259 s each).

Add `gauge-batches23` and `prices-final23` as separate [comparisons](incremental-score.md#track-pilot-detections-across-hosts) to the [first seven](#private-annotations-and-retention). The nine reports contain 205 appearances at 191 formerly uncredited sites. Of these, 165 lacked a retry, 25 survived and one had a partial retry. Prioritizing static arguments before Lite preserves three hosted detectors. The four-input simulation selects a detector for all 191 and tested alternatives for the six displaced hosted detectors. It omits two inputs whose controls fail against the older compiler. No acceptance credit.

### Static dispatch and inherited equality

Use the [paired lists](experiments.md#additional-selections-on-macos-arm64). Both fixtures passed REPORT and STRICT with optional optimizations enabled and disabled on both K2s. They also passed 144 runtime checks on JDK 17, 21 and 25.

- `publish-order` now has two operations in the target file. On `c01ffd46` seven of 13 initialization trials changed values, four survived and two failed compilation. `withdraw-first23` caught one of those failures as a call to the unrelated operation between file initialization and the default. It retained the seven. Four survived and one failed compilation. `withdraw-more23` repeated all four remaining hosted or local detections. All 12 public changes matched `ea345321` (66 K2 launches per revision, 160 / 164 s).
- An exploratory runtime annotation on a renamed equality parameter produced two cross-version disagreements, one application failure and 28 survivors on `ea345321` (70 launches, 177 s). Both versions lost the parameter name but only 2.4.21 lost the annotation. No credit. Test a plain parameter and a binary annotation instead. Neither may expose a runtime annotation. Both must retain their source names and accept the same calls.
- At `ea345321`, compare `prior-supply23` (78 launches, 209 s) with `parcel-name-now23 supply-extra23` (96 launches, 273 s). On 28 common sites, retain seven and add three. Of the rest, 16 survived, one failed compilation and one failed at runtime. Of five newly reached sites, four survived and one changed. All four new observations replaced `candidate`, `key` or both with `other`. At `b3864986` the same inputs had 20 survivors, one compiler failure and six previously known changes (74 launches, 208 s). The older compiler does not take the same path through inherited methods. Keep the four newer detections separate.

Add `withdraw-first23 withdraw-more23` as one [comparison](incremental-score.md#track-pilot-detections-across-hosts) to the [first nine](#projected-varargs-and-lite-defaults). The 208 appearances reduce to 192 sites including the recovered compilation failure. All 192 still have a selected detector in the four-input simulation. No acceptance credit.

### Dynamic companion discovery

Replay the [paired lists](experiments.md#additional-selections-on-macos-arm64). The hosted run did not schedule `store-providers` for these 26 sites. Looking up a companion should initialize the private nested class’s inherited annotation first. A later class initializes its enum only when queried. The second owner has no companion and still initializes two enums.

- `store-headers00 store-late00` and `store-headers-now00` found the same seven changes at both revisions. Four dropped the nested events, two dropped all events and one dropped only the later enum. Thirteen survived and six failed compilation (74 K2 launches per revision, 202 / 213 s). Both modes passed REPORT and STRICT and all 72 runtime checks on JDK 17, 21 and 25.
- `store-linked00` found 22 survivors, three compiler errors and one application failure (52 more launches, 170 s). A separate frozen reader of private and companion classes found four changes, seven survivors and two compiler errors (82 launches, 171 s). One was already credited and three duplicated the results above. Keep the existing input.
- A discarded `live-policy` experiment added the original library to `INDEXED_LIBRARIES` at `b3864986` with `integration/` from `8145d1d4`. Replay slots 418 853 1073 1408 1423 2306 2321 3317 4319 4637. Five survived, four failed compilation and one blocked the merge (58 launches, 136 s). Both marked runs at 1073 logged a missing annotation factory after dependency replacement. The application returned an empty list with extra output. Preserve the harness failure and give no credit.

Add `store-headers00 store-late00` as one [comparison](incremental-score.md#track-pilot-detections-across-hosts) to the [first ten](#static-dispatch-and-inherited-equality). The 215 appearances reduce to 199 sites. Of these, 172 lacked a retry, 25 survived, one had a partial retry and one was unconfirmed. The four-input simulation selects a detector for all 199 and has tested alternatives for the six displaced hosted detectors. Two inputs with failing older controls remain outside the simulation. No acceptance credit.

### Binary ownership and public warnings

At `c01ffd46` all four planned inputs survived a change in `IndexScope.inCurrentModule`. With a binary Java intermediate, `internal-paths` lost one of two overloads, the subclass’s inherited internal method and an inherited property. Both K2s agreed.

- Replay the [paired lists](experiments.md#additional-selections-on-macos-arm64). `external-origins00` and `external-origins-now00` each had one additional detection, 19 survivors, four compiler errors and one application failure (52 more K2 launches per revision, 137 / 148 s, reusing `toolbar-previous` and `lineage-old` controls). `parent-shapes00` found 21 survivors and four compiler errors (60 launches, 156 s).
- `paths-zw00` and `paths-xd00` check 23 public calls and 16 fallback warnings. They retained all 21 hosted witnesses from this input, the earlier `toolbar-previous` witness and the new one. All 23 reproduced the same application changes across revisions. Eleven survived, one failed at runtime and none gained diagnostic credit (126 launches per revision, 333 / 332 s). An extra warning on the failed call earned nothing. REPORT and STRICT agreed with and without optional passes, including 72 directory and JAR runs on JDK 17, 21 and 25.
- At `ea345321`, `again-omissions00` found seven value changes across 14 sites, with two survivors, four compiler errors and one application failure (50 launches, 124 s). `again-freight00` yielded three value changes, four survivors, seven compiler and 14 application failures (70 launches, 167 s). An explicit vararg default with a dependent length on declared, inherited and overridden methods found only a repeated change, 12 survivors, three compiler and four application failures (50 launches, 126 s). No new profile.
- In an incremental prototype, a changed constant recompiled the query while the class with a private annotation argument stayed untouched. Five survived, one failed compilation and three blocked the merge (70 K2 launches, 168 s). The edit produced invalid IR at the private argument and left no clean rebuild. Keep the incomplete histories outside the campaign.

Add `external-origins00` as one [comparison](incremental-score.md#track-pilot-detections-across-hosts) to the [first eleven](#dynamic-companion-discovery). The 216 appearances reduce to 200 sites. Of these, 173 lacked a retry, 25 survived, one had a partial retry and one was unconfirmed. The four-input simulation selects a detector for all 200 and keeps tested alternatives for six displaced hosted detectors. No acceptance credit.

### Binary defaults and bound getter initialization

Use the [paired lists](experiments.md#additional-selections-on-macos-arm64) at `b3864986` and `ea345321`. All 24 changes reproduced exactly on the second compiler revision. Each profile also passed REPORT and STRICT with optimizations enabled and disabled, including 216 runtime checks across JDK 17, 21 and 25.

- At six positions the four hosted inputs survived. `external-access00` exposed **three changes** to the public warnings for two omitted private class literals, one inside another annotation. Supplying the literal and using a public default stayed quiet. Ten survived and eight failed compilation. `external-creators00` exposed **three changes** to the warnings for `createInstance`. Two flagged only the class with a required secondary overload and one flagged all five valid calls. Fifteen survived. The two profiles cost 204 K2 launches per revision, 399 / 417 s.
- In `stock-full00` the two property reads left initialization unchanged. Reading bound getter parameters must initialize the enum default on the argument of `Comparable`, then another one on the argument of an indirect superclass. **Two additions**, 16 retained, two survivors and one compiler error (86 launches per revision, 255 / 245 s). A further 18 trials in `stock-callers00` with the same controls produced 15 survivors and three compiler errors (36 more launches, 103 s).

Add `external-access00 external-creators00` together, then `stock-full00` separately to the [first twelve](#binary-ownership-and-public-warnings) [comparisons](incremental-score.md#track-pilot-detections-across-hosts). Replay reduced 224 appearances to 208 positions. The hosted schedule did not retry 179 of these leads, 27 survived, one had a partial retry and one was unconfirmed. The four-input simulation selects a detector for all 208 and retains alternatives for the six displaced hosted witnesses. No acceptance credit.

### Generic parents and a private nested type

Use the [paired lists](experiments.md#additional-selections-on-macos-arm64) at `b3864986` and `ea345321`. All 40 public differences repeated exactly on both revisions. Both profiles passed REPORT and STRICT with optimizations enabled and disabled, including 144 runtime checks across JDK 17, 21 and 25.

- `channel-reads00` outside the index lost an extension function marker or truncated the generic parent list. Nine survived, nine failed compilation and seven applications failed (66 K2 launches in 149 s). With JVM fallback, `channel-classes00` and `channel-edges00` exposed both changes plus seven public warnings on successful calls. **Nine additions**, six previously unpaired across all 167 inputs, one exhausted and two with untried pairs. Of 43 trials, 12 survived, 17 failed compilation and five applications failed (114 launches in 273 s). At `ea345321` repeat the first 18 and the three detecting edges with the same controls (70 launches in 182 s).
- `entry-call00` kept a public factory visible beside a private nested class of the same name. An extra warning on the otherwise safe `members` lookup **added one** after this input had survived. Of the 30 other changes, 27 retained earlier detections and three overlapped other profiles. Five survived, three failed compilation (292 launches per revision in 543 / 515 s).

Add the two channel pilots together, then `entry-call00` separately to the [first fourteen](#binary-defaults-and-bound-getter-initialization) [comparisons](incremental-score.md#track-pilot-detections-across-hosts). Replay reduced 234 appearances to 218 sites. The hosted schedule left 188 untried, 28 survived, one had a partial retry and one was unconfirmed. The four-input simulation selects a detector for all 218 and keeps tested alternatives for the six displaced inputs. No acceptance credit.

For an independent [unchanged-method comparison](incremental-score.md), pass each named selection below using `--base-pilot` at `b3864986` or `--head-pilot` at `ea345321`. Run adapters separately. Limit the comparison to the 236 distinct `(id, profile)` pairs in the 218 positions above. Each pair has `observations[profile].state == "reproduced"` for its base ID on at least one plan, with no contradictory trial. The ten final `recheck-*` selections repeated 28 application and two diagnostic changes (186 K2 launches in 483 s, reusing controls for `job-index` and `unindexed-members`).

```text
Ordinary base
abstract-reviewed bills-inventory calendar23 channel-classes00 channel-edges00 chart-parents
class-query-zw class-retention23 depot-checks elsewhere-mail entry-call00 external-access00
external-creators00 factory-menus gates-turn22 gauge-batches23 head-access21 histogram-zw keep-replacement
kilograms23 labels-registered layer-old23 loads-handles mail-report21 paths-zw00
planned-away-annotation-keys planned-away-compatibility planned-away-factory-keys planned-away-scope
prior-inherited projected-zw raw-initial21 reference-zw repeat-factory-stability repeat-fixed
repeat-live-parents repeat-text revisit-job revisit-job-more revisit-token rows-published screen-keys
station-visible stock-full00 store-fields store-headers00 store-late00 tag-lookup23 tag-others23
ticket-final22 ticket-keys-now turnstile23 withdraw-first23 withdraw-more23

Ordinary head
access-live21 again-job-index again-station-labels again-text-relays again-ticket-keys bills-wide
calendar-now23 channel-classes-now00 channel-edges-now00 chart-labels-live class-key-base class-key-views
class-retention-now23 copy-old-keys copy-references entry-call-now00 external-access-now00
external-creators-now00 gates-turn-now22 gauge-batches-now23 histogram-probe kilograms-now23 labels-live
layer-old-now23 live-class-changes live-retained mail-flags21 menus-published menus-published-rows
paths-xd00 query-factories recheck-batch-fields01 recheck-depot-routes01 recheck-generic-registry01
recheck-job-index01 recheck-raw-types01 recheck-scope01 recheck-stock-levels01 recheck-unindexed-members01
repeat-companions22 repeat-factory22 screen-keys-current stock-full-now00 store-headers-now00 tag-now23
ticket-current22 traits-abstract turnstile-now23 withdraw-first-now23 withdraw-more-now23

Adapters base
lite-owners-final prices-final23 repeat-facade

Adapters head
prices-final-now23 recheck-facades01 recheck-lite-owners01
```

### Command and method parameters

Use the [paired lists](experiments.md#additional-selections-on-macos-arm64) with the fixtures at `8b008156`. Each updated source passed REPORT and STRICT with optional optimizations enabled and disabled on both K2s. Each mode pair includes 36 runtime checks on JDK 17, 21 and 25 per revision.

- `actions-original01` exercised 16 of 20 requested sites (seven survivors, eight compiler errors and an application error, 40 K2 launches in 96 s). Inherited defaults and nullable value-class defaults reached three more. `actions-flags01` exposed **three missing parameters** and matched the prior outcomes on all 16. `actions-kept01` retained all 35 prior detections (192 launches in 539 s combined). The object receiver remained outside this input. At `ea345321` the 59 trials found 38 changes, 11 survivors, nine compiler errors and one application failure (202 launches, 563 s).
- `decoder-prior01` had five survivors and two errors on seven positions (14 launches, 40 s). With a second variable bounded by the first, the generic registry caught **one substitution of the owner's Key for method variable B** in both the parameter and result. Four survived, one failed compilation and one application failed. All 15 earlier witnesses remained and all 16 repeated at `ea345321` (86 launches per revision in 219 / 213 s).
- Dynamic flags in `release-parents` distinguish an enum with an abstract member from its entries, a data class, a Number subtype and a client of the replaced library. `typeflags-before01` detected one of 11 (66 launches in 171 s). The new reader kept it and **added three**. One enum became abstract and two hierarchy changes mislabelled non-data types. Seven survived. Both revisions reproduced the four changes (78 launches each, 204 / 174 s).
- `pick-exact01` caught **one new public warning change** when method lookup fusion was disabled. Four survived (22 launches per revision in 57 / 53 s). `pick-flags01` and `pick-permits01` caught **one further visibility change** through both function and accessor metadata (20 launches in 63 s). Both responses repeated on the newer compiler (16 in 50 s). The other six `pick-*` selections on the old compiler added nothing across 48 trials (36 survivors, six compiler errors, five application errors and one disagreement, 112 launches in 313 s).
- Cross-checks added six earlier `supply-extra23old` receiver witnesses and eight existing changes from `shelf-prior01`, `columns-prior01` and `shapes-earlier01` to the comparison against the hosted inventory. The eight reverse trials cost 42 launches in 133 s. Five more field initialization differences repeated on the newer compiler (20 in 67 s), all overlapping earlier evidence.

For [hosted comparison](incremental-score.md#track-pilot-detections-across-hosts), add seven comparisons to the [first sixteen](#generic-parents-and-a-private-nested-type). Group the two actions pilots, the six receiver positions, the eight reverse trials, both updated decoder pilots, the updated directory reader, `pick-exact01` and the two visibility selections separately. Replay reduced 263 appearances to 241 positions. The hosted schedule left 210 without a retry, 29 survived, one had a partial retry and one was unconfirmed. The four-input simulation retains a detector for all 241 and tested alternatives for the same six displaced inputs.

For the [unchanged-method comparison](incremental-score.md) use the previous ordinary base list with `decoder-both01 decoder-kept01` replacing `revisit-token`. Add `actions-flags01 actions-kept01 supply-extra23old shelf-prior01 columns-prior01 shapes-earlier01 typeflags-new01 pick-exact01 pick-flags01 pick-permits01`. On head replace `recheck-generic-registry01` with `decoder-now01` and add `actions-now01 supply-extra23 shelf-read headers-lookup shapes-reified repeat-batch-fields01 typeflags-now01 pick-exact-now01 pick-flags-now01 pick-permits-now01`. Keep both adapter lists. Of 260 distinct position and input pairs, 259 on 240 unchanged positions repeated identically. One `physicalDeclaration` receiver witness repeated in a modified method and stays separate.

### Changes since the hosted compiler

At `8b008156` run the [incremental comparison](incremental-score.md) from `b3864986` to `ea345321` with `--check-head-fixtures`. Use `send-form01` on base and the following head pilots.

```text
packages-arrays again-freight00 stamps-safe01 gauge-others-now23 supply-extra23 again-omissions00
actions-now01 bridge-body01 bills-slot01 send-kind01 send-kept01 owners-each01
```

All 57 paired positions among 52 modified and 14 new sites ran. The 95 trials produced 23 changes, 32 survivals, 18 compiler errors, 19 application failures and three disagreements. **19 distinct detections** comprise nine in `kotlinCall`, eight in `methodBits` and two in `physicalDeclaration`. The 14 new positions are ten in the parameter loop and four in `anyMethodDeclaration`. None has a witness. Four modified `emitParameters` positions also remain open. Seven concrete bridge decisions and two Any-method modality branches reached only 2.5.0. These pilots supply no acceptance credit.

- `send-inline01` and `send-prior01` detected two of 14 (42 launches, 116 s). Reading each inherited overload's modality added two, one overlapping actions. Nine survived and one failed compilation. Both earlier detections repeated unchanged (46 launches in 131 s). At `b3864986` both remained and one more overlapped `archived-annotations` (26 launches, 71 s).
- `bridge-body01` and `bills-slot01` produced five survivors and three compiler errors (16 launches, 48 s). `owners-each01` reached the nine one-sided positions and recorded three disagreements (18 in 60 s). The platform array control found 15 survivors, four compiler errors and three application failures (54 in 130 s).
- Exclude superseded exploratory fixtures from this current-input comparison. The [guarded reruns](#receiver-checks-and-unintended-exceptions) of the array experiment and `stamps-safe01` turn new invocation failures into application errors. The latter retained two modality changes and rejected two apparent detections (20 launches in 53 s). Fixture checking rejected both the removed array experiment and the superseded stamps source before output. The 12 matching head pilots gave identical findings with and without this check.

### Constructor visibility

At `3a4d2a6f` the [constructor checks](experiments.md#additional-selections-on-macos-arm64) inspect two constructor visibilities without invoking them. A local argument class introduced two compiler errors at formerly detected property sites. Moving the argument types to the existing binary library preserved those checks. Reading metadata did not initialize either enum. REPORT and STRICT passed with optimizations on and off on both K2s, including 36 JVM checks per revision across JDK 17, 21 and 25.

- `card-read06` and `card-read-now06` each yielded 17 application changes, one REPORT change and eight survivors (98 K2 launches in 255 s each). All 15 hosted detections and two earlier pilot detections remained. **One new witness** changed the public constructor to protected. At that site two hosted applications failed and one survived.
- Add `card-read06` as comparison 24 to the [hosted replay](#command-and-method-parameters). Of 266 appearances, 242 are distinct. Previously 211 lacked a retry, 29 survived, one had a partial retry and one was unconfirmed. Four-input simulation selects a detector for all 242 and tested alternatives for the same six displaced inputs.
- For unchanged methods replace `head-access21 pick-permits01` with `card-read06`, and `access-live21 pick-permits-now01` with `card-read-now06`. The current-fixture check rejects the old permits input. All 260 comparisons on 241 unchanged sites reproduced exactly. The modified receiver method stays separate.
- Extend the [changed-method comparison](#changes-since-the-hosted-compiler) with `emit-actions02 emit-stock02 emit-depots02`. Invocations yielded 12 application errors and eight survivors. Reading parameters without calling caught an **extra constructor receiver and missing parameters**. Eight survived (64 additional launches in 180 s for the three pilots). Across 125 trials, 25 value changes detect 21 distinct positions, 20 modified and one new. The rest were 48 survivals, 31 application errors, 18 compiler errors and three version disagreements. No pilot contributes to acceptance.

### Inherited enum members

Use the [enum selections](experiments.md#additional-selections-on-macos-arm64) at `4240cfdf`. Inspect the names, visibility and finality of five inherited members separately from the declared inventory. Leave out `finalize` because JDKs differ on its presence.

- All ten survived `enum-prior03` (20 additional K2 launches in 56 s). `enum-read03` caught **one change** from protected to internal on `clone`. Nine survived. `enum-kept03` kept 22 hosted detections and one earlier pilot detection. All 24 repeated unchanged at `ea345321` (122 launches per revision in 328 / 331 s). Both REPORT and STRICT passed with and without optional optimizations, including 36 JVM checks per revision.
- For [comparison 25](#constructor-visibility) add both updated base selections against the hosted campaign. The 268 appearances cover 243 distinct new positions. Of these 212 lacked a retry, 29 survived, one had a partial retry and one was unconfirmed. Keep `route-registry` ahead of `array-roles` for function flags to retain the previous detector. Simulating four inputs selects all 243 and the same six tested alternatives.
- For unchanged methods replace `reference-zw` with `enum-read03 enum-kept03` and `copy-references` with `enum-read-now03 enum-kept-now03`. All 261 comparisons on 242 unchanged positions repeated identically. One additional position is in a modified method.

### Replacement value arguments

In [the invoice pilots](experiments.md#additional-selections-on-macos-arm64) add a method to a binary parent after compiling two subclasses. Compare a supplied value, a named null and an omitted copy for a quantity and a nullable quantity. Rendering deliberately compares the amount. The separate [representation defect](regressions/README.md) remains open.

- All nine survived `invoice-prior02` (54 K2 launches in 129 s). `invoice-change02` caught all nine in `MetadataGenerator.emitValueArguments`. The non-null argument produced null in place of zero. It also kept the three hosted detections. Five survived and one application failed. Both revisions agreed (138 launches each in 354 / 333 s). REPORT and STRICT agreed on eight warnings per K2 in both modes. All 36 runtime checks passed on each revision.
- Ten further candidates in `invoice-extra02` yielded five survivors, four compiler errors and one application error (32 additional launches in 88 s).
- Add `invoice-change02` as [comparison 26](#inherited-enum-members). The 277 appearances reduce to 252 sites. Previously 221 lacked a retry, 29 survived, one had a partial retry and one was unconfirmed. Compare both invoice runs across revisions. All 270 comparisons on 251 unchanged sites repeated identically. Simulated four-input scheduling selected all 252 and the same six tested alternatives.

### Binary dispatch failures

The [shared query](../binary-arguments/Query.kt) reports receiver errors as `wrong`, a null receiver as `null` and an argument cast inside the bridge as `cast`. In each independently replayed ledger, split the `binary-arguments` application witness at ` / ` and inspect the second field by position. The first nine calls reject a sibling receiver. After the value and write count, three calls fail inside an erased bridge. Compare both directions. Totals alone miss the swap.

- Among 40, 42, 42 and 30 credited cases at `1777b518`, `646b0741`, `33c60d07` and `c01ffd46`, one each changed only exception kinds (slots 2226, 2310, 2417 and 591). The published ledgers and scores stand. The [mutation launcher](BinaryArguments.kt) now rejects unexpected exceptions before printing a result. Successful calls and changed writes remain observable.
- Against `c01ffd46`, [the guarded pilots](experiments.md#additional-selections-on-macos-arm64) retained 29 detections. Slot 591 and a second case from `depot-shape02` now failed the application (130 launches in 440 s, plus 18 in 66 s for discovery). At `ea345321` the same 29 reproduced identically. Six exception swaps in `foreign-original02` became application failures. Two other application errors and three survivors remained (34 launches in 137 s before and 148 in 548 s after). None contributes a new detection.

### Dispatch diagnostics and static methods

- `6193143a` checks the [shared query](../binary-arguments/Query.kt) at 120 calls. The [binary mode checks](experiments.md#additional-selections-on-macos-arm64) confirmed 72 matching REPORT and STRICT warnings per K2 and mode and 36 runtime checks per revision. The two `query-reports` pilots retained both dispatch changes. The same ten lowering and reporting sites survived. The guarded launcher rejected two application failures on the earlier compiler and eight on the newer one. Three more survived on the newer compiler. Costs were 42 / 60 K2 launches in 164 / 239 s.
- Extend the [changed-method comparison](#constructor-visibility) with `query-reports-now02` and the six `bits-` selections. Among 19 method-flag trials (60 launches in 197 s) only `member-contract` caught the loss of enum `valueOf` and `values`. Schedule this view alongside `actions`. The 150 trials now have 26 value changes at **22 distinct sites**, 65 survivors, 38 application errors, 18 compiler errors and three version disagreements. All nine detected method flags keep a selected witness even with the suite and slots competing.
- At `2015102a` use `--check-head-fixtures` in [the incremental comparison](incremental-score.md). Substituting `foreign-guard-now02` now fails because its public diagnostic expectations are stale, even though its Kotlin files match. Both unchanged-site reports below and the changed-method report remained byte-identical with current inputs.

### Sealed provider hierarchy

[Read a sealed class](experiments.md#additional-selections-on-macos-arm64) through the generated provider and compare with Full. Keep the reader outside the mutated module. Resolve the nested types, sealed subclasses, companion, star projection, type parameters, substituted parents and class annotation separately.

- All four survived `schema-before02` (eight added launches in 26 s). `schema-paired02` detected four losses of public class information and retained seven earlier detections. Five survived and three failed compilation. Both revisions agreed (72 launches each in 199 / 212 s). No REPORT or STRICT warnings occurred. All 36 runtime checks per revision passed. The separate `schema-parents02` sweep had 19 survivors, four compiler errors and two application failures (50 additional launches in 136 s).
- Add `schema-paired02` as [comparison 27](#replacement-value-arguments). The 288 appearances cover 256 distinct sites. Previously 225 lacked a retry, 29 survived, one had a partial retry and one was unconfirmed. The simulated four-input schedule retains all 256 and the same six tested alternatives. For unchanged sites replace `screen-keys` and `screen-keys-current` with the corresponding schema pilots. All 274 pairs on 255 unchanged sites repeated identically.

### Nested extension types

- Two [screen controls](experiments.md#additional-selections-on-macos-arm64) expose the same function interface under a list in a direct parent. Only the button takes an extension receiver. Slot 2502 survived the earlier hierarchy (two added launches in 11 s). The new reader detected the lost receiver and retained one earlier detection. Ten survived, three failed compilation and one failed the application. Slots 2309 and 4318 lacked paired coverage. The remaining ten earlier detections also held. The same 26 repeated at `ea345321` (88 launches per revision in 245 / 222 s). All 36 runtime checks per revision passed without warnings.
- Include both `screen-roles` selections as comparison 28. The 300 appearances cover 257 distinct sites, including 226 without an earlier retry. All still have a selected witness in the simulated schedule (4,326 paired sites and 16,235 planned trials). Substitute these two selections and `screen-roles-now02` for the preceding schema pilots in the unchanged-site comparison. All 275 pairs on 256 unchanged sites repeated identically.
- Separately `invoice-convert02` found 19 survivors, five compiler errors and two version disagreements in shared reference generation (1235 and 2818). Slot 4192 lacked a paired trial. No detection in 98 additional launches over 230 s.

### Form parameters

- Compare [the same form](experiments.md#additional-selections-on-macos-arm64) through Full and a frozen reader. A private argument annotation and runtime type annotations distinguish the direct receiver, a nested receiver, an explicitly projected element and a plain function. Also check default and vararg names.
- Three sites survived the earlier reader (six added launches in 20 s). The new reader exposed two losses of type annotations. One dropped only the projected element label. The other lost all three labels and both receivers. The remaining site survived. Adding optional and repeated arguments also recovered two flag detections missed by the first prototype. Both revisions confirmed 20 of 21 including all 12 prior reader detections (94 launches each in 283 / 284 s). All 36 runtime checks per revision passed without warnings.
- Include both `form-extras` selections as comparison 29. The 314 appearances cover 259 distinct additional sites. Previously 228 lacked a retry, 29 survived, one had a partial retry and one was unconfirmed. Replace both `screen-roles` runs and `screen-roles-now02` with these form pilots and `form-extras-now03` for the unchanged-site comparison. All 277 pairs on 258 unchanged positions repeated identically.
- [Preview the schedule](incremental-score.md#preview-changed-inputs-on-one-compiler) with the hosted campaign and the ordinary and adapter base arms from the comparison above. Add `query-reports02`, `send-form01`, `order-fallback22` and `parcel-name23`. All 74 pilots replayed in 111 s with no competing observations. The planner used 56 refreshed and 131 frozen inputs (4,326 paired sites, 16,237 planned trials). `dispatch-orders` and `stamp-methods` require the newer compiler. All 20 edited inputs had fresh controls, with 47 old detections still awaiting direct repeats.
- Receiver follow-ups `loads-guard03` and `depots-guard03` gave three survivors, two compiler errors and one application failure (12 additional launches in 42 s). A no-argument pipeline still failed before method entry at slot 591 (14 launches in 39 s across three sites). No credit. In separate sweeps `parent-edges03` had two survivors and seven compiler errors (56 launches in 108 s). A registry with several upper bounds and field accessors had 14 survivors, three compiler errors and one application failure (44 launches in 115 s).

### Private extension groups

- Both changes survived every paired hosted input. [Separate declarations](experiments.md#additional-selections-on-macos-arm64) now distinguish an ordinary property beside a private extension property from an ordinary method beside a private extension method. On both K2s one change dropped `caption` and another added warnings for two empty extension groups. The original 21 decisions still match the archived logs. The new contract checks all 28 positions.
- `private-table` kept all 11 prior detections and added two. Two mutations survived and two failed compilation on each revision (136 K2 launches in 246 / 269 s, plus 36 runtime checks each). A prototype extending `hidden` instead lost two earlier detections to compiler errors. Keep that input unchanged.
- Add `tables-paired03` as comparison 30. The 316 appearances cover 261 additional sites. Previously 228 lacked a retry, 31 survived, one had a partial retry and one was unconfirmed. Compare with `tables-now03` on the newer compiler. All 279 pairs on 260 unchanged positions repeated identically.

### Edited input retries and blocking evidence

- The four [replay selections](experiments.md#additional-selections-on-macos-arm64) kept all 47 pending detections (27 binary arguments, 11 abstract constructions, four reified shapes, five facades). With existing controls they required 188 additional K2 launches in 617 s.
- Three `ClassAnalyzer.literalClass` changes produced invalid IR at the separately compiled query. The library logged its markers. The query failed without the expected markers on both K2s and both compiler revisions. The verifier retained three `harness_error` outcomes on each revision. On the earlier compiler two more trials survived, three failed compilation and two failed at runtime (56 launches in 117 s, then 30 in 59 s on the newer compiler).
- Run these two failed pilots separately with the `tables-paired03` and `tables-now03` inputs respectively. Use each ordinary plan and expect merge exit 1.

```bash
# b3864986
at_slots columns-literal03 columns 179 199 315 728 2561 3066 3503 3543 4514 4614
# ea345321
at_slots columns-edges-now03 columns 2564 3067 4634
```

[Preview](incremental-score.md#preview-changed-inputs-on-one-compiler) at `1364baa1` with the previous 74 pilots, `tables-paired03`, the four retries and `columns-literal03`. Independently replaying all 80 pilots took 120 s. All 261 leads and alternatives for the ten displacements remained scheduled. No conflicting observations or pending repeats. Of 1,143 trials the three blockers were outside this four-input schedule. Widening the budget needs a fresh review.

### Static lookup and abstract receivers

- [Compare the two original `defaults` selections with the expanded fixture](experiments.md#additional-selections-on-macos-arm64). A typed enum `valueOf` receives an integer, then a valid name. Full initializes both entries before the first rejection. Eight mutations delayed initialization until the retry, six in static argument preparation, one in the owner check and one in early value validation. The rejection type and successful result stay fixed. Ten shared positions kept one prior detection, added eight and left one survivor. The original fixture used 30 K2 launches in 98 s. Of 31 tested by the new fixture nine changed, 13 survived, seven failed at runtime and two failed compilation (88 launches in 266 s). All ten comparisons repeated at `ea345321` (46 launches in 144 s). Both revisions passed 36 runtime checks apiece with five warnings on 11 decisions.
- Four `matchesDescriptor` changes exhausted both hosted inputs. `courier-calls` caught all four accepting an interface-only receiver through both positional and named dispatch. The reversed parent order exposed a fifth at a previously untried position. The 17 trials left seven survivors and five compiler errors (44 additional launches in 141 s). The five changes and one survivor repeated at `ea345321` (22 in 82 s). Comparing `3807b46f` with `b456b00f` moves the input from third to first without changing the selected sets. Ten earlier trials could be skipped.
- Add `delivery-values03 delivery-wrap03` and `ship-methods04 ship-dispatch04` as comparisons 31 and 32. The 329 appearances cover 274 distinct additional sites. Previously 241 lacked a retry, 31 survived, one had a partial retry and one was unconfirmed. Compare with the corresponding `-now` runs. All 292 pairs on 273 unchanged positions repeated identically.
- The [preview](incremental-score.md#preview-changed-inputs-on-one-compiler) at `a53b82ca` added those four runs and `bill-shapes04 labels-reader04 field-loads04` to the earlier 80. The last three left 25 survivors, 18 compiler errors and three runtime errors in 92 additional launches and 260 s. All 274 leads and ten alternatives remain selected. Among 1,237 trials the same three off-budget blockers remain. Newly paired inputs or changed fixtures leave 102 further pairs to check on 81 exhausted and four previously unpaired sites.

### Reopened inputs and provider completeness

- The [87-pilot preview](#static-lookup-and-abstract-receivers) identified 65 edited and 37 newly paired trials at 85 sites. All 102 now have outcomes, including nine outside the budget. Two exposed changes, 52 survived, 36 failed compilation, four failed at runtime, one failed REPORT validation and seven disagreed across K2s. Ten trials were available in `lite-owners-final-extra gauge-others23 invoice-extra02 projected-reports station-static04 registry-metadata04`. The 20 [`reopen-` runs](experiments.md#additional-selections-on-macos-arm64) used 200 additional K2 launches in 568 s. The two new source selections `station-static04 registry-metadata04` used 64 in 213 s including 25 trials outside the 102.
- `chart-labels` caught a missing annotation batch on both direct and indexed reads. `menu-registry` caught a Java subclass reporting only its local property despite an inherited internal property. Another trial on that reader caught ten owners losing available groups when recording parent methods. All three changes, 13 survivors and five compiler errors repeated at `ea345321` (56 in 152 s).
- Seven disagreements concerned inherited internal members. At 4638 both K2s lost the same overload and property in `factory-menus`, but only 2.5.0 also lost a Java override group. The standalone `internal-paths` application failed on 2.5.0. As a sensitivity check, add `internal-paths` to `PARTIAL` at `d6e96b23` and retry 116 688 689 1888 2017 2113 2541 2717 2863 4013 4146 4160 4638 4667 with Full fallback. All survived (40 launches in 124 s). Keep the original standalone checks.
- Add `reopen-chart-labels04` and `registry-metadata04` as comparisons 33 and 34. Of 332 appearances, 277 sites are distinct, including 43 exhausted and 24 newly paired. Compare with `charts-batches-now04 registry-metadata-now04`. All 295 pairs at 276 unchanged positions reproduced.
- [Replay](incremental-score.md#preview-changed-inputs-on-one-compiler) the 87 pilots with the six earlier selections and the 20 new runs. At `a53b82ca` the planner skipped the new parent-method observation. At `d312ae31` all 277 and all ten alternatives fit. The same three blockers in 1,389 trials remain outside the schedule. Checking the five other newly scheduled provider trials in `registry-record04` retained one hosted witness, left two survivors and produced two compiler errors (12 in 51 s). Every previous detector in the two affected methods stays scheduled.

### Inheritance diagnostics and enum statics

- [Replay the paired selections](experiments.md#additional-selections-on-macos-arm64). All four hosted inputs survived at 126. With `marker-edges`, three public REPORT warnings disappeared for inherited functions and properties. Of six positions, three survived and two failed compilation (14 additional K2 launches in 40 s, then 24 in 57 s on the newer compiler). The 15 other marker trials retained one hosted detection, with 13 survivals and one compiler error (32 more launches in 94 s).
- Prioritizing this input displaces `binary-slots` at 2993. Compare `tables-paired03 tables-publish04` with `routes-ambiguous04`. Full rejects a unique match when an extension and ordinary method share a name. Returning the ordinary method and dropping its warning exposed two changes already found by `binary-slots`, including 2993. The original lookup retained 13 changes. Three survived and two failed compilation. The five earlier publication checks cost 24 additional launches in 59 s. Each expanded run used 156 launches (292 / 360 s).
- Compare both `form-extras` selections with `screen-statics04`. The frozen reader retained 20 detections and exposed **one new omission** at 1118. Both enum functions and the entries property became unavailable. Three survived and two failed compilation (106 launches per revision in 335 / 324 s). Extending a different reader in `route-registry` lost a prior witness to a compiler error, so keep that reader unchanged. Both revised fixtures passed REPORT and STRICT checks with optimization on and off and 36 runtime checks each per revision across JDK 17, 21 and 25.
- Replace comparisons 29 and 30 with `screen-statics04` and `routes-ambiguous04`. Add `groups-markers04 registry-record04` as comparison 35. The 334 appearances cover **279 distinct additional sites**. Compare the three new or updated detectors with their `-now` runs. All 297 pairs on 278 unchanged sites reproduced.
- [Preview](incremental-score.md#preview-changed-inputs-on-one-compiler) at `9907bebc` with the previous 113 pilots. Replace all six earlier `private-table` and `route-order` selections with `routes-ambiguous04 routes-remaining04 screen-statics04 screen-extra04`. Add `registry-record04 groups-markers04 marker-publish04 orders-shape04`. The two remaining private lookups, 12 extra reader trials and seven static lookup trials yielded eight survivals, 12 compiler errors and one runtime error (44 additional launches in 134 s). Of 1,422 trials, three blockers remain off schedule. All 279 leads and 11 alternatives fit. The remaining 1,526 candidates include 282 newly paired, 201 previously untried and 1,043 edited retries.

### Static calls, serialization and changed defaults

- [Run the 14 `schedule-` selections](experiments.md#additional-selections-on-macos-arm64) from the previous [four-input preview](incremental-score.md#preview-changed-inputs-on-one-compiler). Of 95 trials, four changed static calls, 62 survived, 19 failed at runtime and ten failed compilation (210 additional K2 launches in 643 s). Three skipped the first enum and delayed the last until after argument reads. One skipped all three. `orders-recheck04` reproduced all four (24 launches, 83 s).
- The six `next-` selections and `invoice-rest05` caught one incorrect annotation default after replacing a library. The omitted count stayed at 1 instead of changing to 2. Eleven survived, 19 failed compilation and three failed at runtime (92 more launches in 293 s). `invoice-reader-now05` reproduced the stale count (eight more launches, 25 s).
- All four hosted inputs survived two changes to implicit dispatch. `serialization` lost the writer with an INSTANCE and three VALUE parameters in both cases. Of 19 trials, three retained hosted observations, 11 survived and three failed compilation (56 launches, 202 s). The seven newer trials retained all five detections alongside one survival and one compiler error (32 launches, 114 s).
- `parcel-entry05` exposed early class initialization on a rejected constructor argument and an accepted raw value in an inherited generic method. Count this as one position (62). Eight survived and three each failed at compilation and runtime (32 more launches in 116 s). `parcel-entry-now05` matched both changes (four more launches, 16 s).
- Add `schedule-static-orders04`, `next-invoice-defaults05`, `serialize-layout04 serialize-keep05` with adapters, and `parcel-entry05` as comparisons 36–39. Of 342 appearances, **287 sites are distinct**. All 305 comparisons on 286 unchanged sites reproduced. For the preview add all 24 base selections to the preceding 115 pilots. At `0c8c4e4e`, 286 of 287 leads and all 11 alternatives fit. The three off-budget failures remain in the 1,585 trials. Moving `parcel-rates` ahead of `lite-parents` for parameter modifiers would gain 62 at the cost of 3785. Keep the existing order.

### Cold constructors and generic type equality

- [Compare the selections](experiments.md#additional-selections-on-macos-arm64) with the [paired delta](../compiler_pilot_deltas.py) on the same plan. Combine `orders-initial22 schedule-static-orders04 receipt-prior05` against `receipt-read05`. The four extra controls survived (eight additional launches, 29 s). The new check retained 12 of 12 witnesses and saw a rejected argument initialize the constructor owner too early. Three survived. The same 13 differences repeated at `ea345321` (66 launches per revision, 243 and 200 s). Ten extra trials survived and nine failed compilation (38 more launches in 113 s). Slot 62 overlaps `parcel-rates`.
- Compare `shelf-plain05 shelf-older05` against `shelf-equals05 shelf-equal-rest05`. Matching reflected parameter and return types with `typeOf<MutableList<String>>()` and `typeOf<Void?>()` retained eight detections and added two. Slot 1265 lost the mutable return match and inverted the bottom-type pair. Slot 2985 lost both return matches. Eight survived, three failed compilation and one failed at runtime. All 22 outcomes repeated in `shelf-both-now05` (68, 72 and 72 launches in 214, 216 and 206 s). Each edited fixture passed 36 runtime checks per revision, including REPORT and STRICT with optimizations on and off.
- For comparison 36 replace `schedule-static-orders04` with `receipt-read05`. Add both edited collection selections as comparison 40. Of 346 appearances, **289 sites are distinct**. All 309 pairs on 288 unchanged sites reproduced. For the [preview](incremental-score.md#preview-changed-inputs-on-one-compiler) at `e246e189`, replace `orders-shape04 schedule-static-orders04 next-static-orders05` with `receipt-read05 receipt-more05 shelf-equals05 shelf-equal-rest05` in the previous 139 pilots. All leads and all 11 alternatives fit within four inputs. Of 1,622 trials, the same three blockers remain off schedule. The single reopened pair outside that budget, `shelf-2537-05`, failed compilation (two more launches, 9 s).

### Replacement defaults on nested annotation arrays

- [Compare](experiments.md#additional-selections-on-macos-arm64) `policy-before05` and `policy-read05` on `b3864986`. Keep both explicit arrays and the cold initialization check. A frozen client now also omits both arguments or supplies just an empty phase array. Six survivors left both omitted arrays at their old empty defaults. One also lost the new nested step in the partially supplied call. Slot 3172 was newly paired on this input. The original detection at 4637 remained and three survived. All eight differences reproduced in `policy-now05` on `ea345321` (62, 94 and 94 launches in 165, 194 and 242 s). Both revisions passed 36 runtime checks each, including REPORT and STRICT with optimizations on and off.
- Add `policy-read05` as comparison 41. Of 353 appearances, **296 sites are distinct**. All 316 comparisons on 295 unchanged sites reproduced. For the [preview](incremental-score.md#preview-changed-inputs-on-one-compiler) at `511f8ca2` add the eleven `trial-` selections, `invoice-factory05`, `shelf-2537-05` and `policy-read05` to the previous 140 pilots. All leads and all 11 alternatives fit. The three off-budget blockers remain in the 1,705 trials.
- The eleven selections produced 12 survivals and 32 compilation failures (88 more launches in 238 s). The indexed invoice input had 21 survivals and six compilation failures (96 in 217 s). Of four reopened pairs in `policy-extra05`, three survived and one failed compilation. Four other trials survived, five failed at runtime and one failed compilation (52 more launches in 133 s). No credit for failures.

### Constructor inventory and replacement annotation values

- [Compare the selections](experiments.md#additional-selections-on-macos-arm64) `outer-base05` and `outer-rows05`. Slots 209, 504 and 4534 lost both constructor lists while the original default read still succeeded. One detection remained and five survived. All nine outcomes repeated in `outer-rows-now05` (28, 34 and 34 compiler launches in 66, 83 and 79 s). All three retries in `outer-reopen05` survived (six more launches, 19 s).
- `class-sizes05` exposed five type parameters instead of one on `Container<T>` at slot 3114. The four hosted inputs had failed at runtime. Eight other trials survived, five failed at runtime and three failed compilation (36 more launches, 112 s). `class-size-now05` reproduced the change (four more launches, 15 s). In `class-emit05`, three survived and nine failed compilation (24 more launches, 66 s). `transit-fields05` retained 1142, with eight survivals, 24 compiler errors and one application error (78 launches, 191 s).
- In `route-values05`, compare each reflected annotation with an explicit Kotlin value after library replacement. Check equality, hash codes and both field names independent of order. Slots 1408, 1423, 2321, 2388 and 3317 survived all four hosted inputs and failed on direct getter access in `policy-extra05`. The value comparison exposed missing defaulted fields. Slot 3094 also lost explicit fields after four hosted application errors. All six changes reproduced in `route-values-now05` (66 launches per revision, 145 and 162 s). Only successful value observations count. Both `outer-local` and `route-contract` passed 36 runtime checks each per revision, including REPORT and STRICT with optimizations on and off.
- Add `outer-rows05`, `class-sizes05` and `route-values05` as comparisons 42–44. Of 363 appearances, **306 sites are distinct**. All 326 comparisons on 305 unchanged sites reproduced. For the [preview](incremental-score.md#preview-changed-inputs-on-one-compiler) at `47ba26bb`, add `policy-extra05 outer-rows05 outer-reopen05 class-sizes05 class-emit05 transit-fields05 route-values05` to the previous 154 pilots. All leads and all 11 alternatives fit. The 1,800 trials include the same three off-budget blockers. Four newly paired `route-contract` slots (826, 1666, 2850 and 4689) remain untested outside the four-input budget.
