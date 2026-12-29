# Compiler mutation progress

## Verified baselines

| Revision | Inputs × budget | Bodies | Paired | Required | Result |
| --- | --- | ---: | ---: | ---: | --- |
| [1777b518](https://github.com/Heapy/reflekt/actions/runs/52492180597) | 88 × 3 | 3,579 | 3,387 | 3,043 | 782 application + 389 REPORT = 1,171 (32.7%) |
| [646b0741](https://github.com/Heapy/reflekt/actions/runs/52541487089) | 93 × 4 | 3,793 | 3,579 | 3,225 | Controls verified, workers still running on December 29 |
| 801323c5 through bfa9f160 | Local targeted pilots | 3,822 | Profile-specific | 3,249 | Identical compiler plan, no full score |
| dd535102 | Local targeted pilots | 3,823 | Profile-specific | 3,250 | 3,643 IDs shared with the preceding local plan |
| 0b8cc162 | Local inventory | 3,930 | Profile-specific | 3,341 | 3,406 IDs shared with dd535102 |

Replayed all 48 original shards and 7,802 trials at `1777b518`. The archived observer reproduced the 3,542 eligible report checks unchanged. The observer at `801323c5` rejects the older `jvm-factories` control because its source contract has changed. Always use the matching checkout. At `646b0741` the pinned controls and routes schedule 12,957 pairs. Coverage alone caps that run at 3,579 with 101 unseen, 28 reached only on 2.4.21 and 85 only on 2.5.0.

## What survived at 1777b518

Of 2,408 uncredited sites, 97 had no hits, 95 hit one version, 317 exhausted paired inputs, four timed out and 1,895 had untried pairs. The open sites had 73,700 unused pairs. The original ceiling of 3,070 required 1,872 of 1,899 open sites (98.6%). Reopening every failure leaves 110 clean exhaustions and a ceiling of 3,277.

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

Check `failed_application_reports` separately. On 155 failed pairs at 98 sites, valid compiler reports changed calls or warnings on both versions. Five other pairs had unverifiable reports. These still earn zero. Try Full-backed controls for `ReflectionLowering.visitCall` (8 sites) and `QuerySpecialization.specialize` (10) so a program can complete after losing direct calls.

Group the 856 by `paired_output` to choose a first probe. This groups identical changed artifacts and report deltas on the same both-target surviving inputs. There are 557 groups, including 117 shared by 416 sites. Other inputs and failures can differ. Always verify each site independently.

- Of 856 paired changes, 427 changed only generated index classes, 162 only file facades and 42 only generated annotations across surviving trials. These are filename groups over verified entry hashes. Try frozen provider consumers for `CallableMetadataGenerator` (63 index-only) and `SharedReferences` (45). Check annotation equality, hashes and spelling for `AnnotationObject` (26). All 47 `MemberLookupFusion` sites changed only facades.
- Of 121 report errors, 34 had conflicting trace totals and 18 malformed summaries. All 12 timeouts were in `FileInitialization.entryName`. Of 36 version disagreements, 21 paired a surviving run with a compiler error and seven had different successful observations. Keep both versions' details even when they disagree only in enum getter visibility or inherited annotations.
- Try new input shapes for unchanged outputs. Replace a binary parent mid-build for `IncrementalLookups.record` (11), and vary the visibility of nested defaults for `AnnotationAccess.canRead` (17). Check generated provider behavior through a frozen consumer.
- For production review, 142 of 161 uncredited `CompilerSymbols` sites hit compiler errors. Of 152 branches where one successor must throw inside its method, 64 are in that file. Consider centralizing repeated symbol cardinality and signature checks in the existing linkage registry.

The [branch scan](../integration/compiler_branch_paths.py) found 119 throwing fallthroughs and 33 throwing jump targets on both K2s. Nine had no hits. All 392 trials at the other 143 sites failed compilation. A caller could handle the exception, so keep every site open to new witnesses. Iterator tests were more productive (101 of 291 credited). Try inputs with nonempty collections before testing empty cases. The two groups contain 152 and 309 sites at `646b0741`, 161 and 316 at `0b8cc162`.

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

**41 distinct additions across 52 sites** including 18 application changes and 23 REPORT changes. All eight collection mutations collapsed distinct Kotlin types despite unchanged JVM classifiers. One reduced 16 distinct types to nine. Grant and revoke transitions caught seven access mutations (38 launches, 299 s). Reading visibility exposed the eighth, which changed public properties and getters to protected.

The public report scan led to ten source-origin candidates. Five added an unwarranted warning for a neighboring source and one for the property read itself. Four others were already detectable with `derivations`. Full and both unmodified compilers agreed with the six passes on and off. REPORT and STRICT matched at four collection, nine access and two origin sites per configuration.

The original `owned` lacked coverage for the Java case. Reading `InvocationTargetException.cause` as ordinary data exposed a spurious unsupported warning and raised the public total from one to two. With optimizations on and off, clean STRICT emitted identical classes to REPORT with no warnings on both versions.

Two `emitMembers` mutations removed all six declared methods while preserving six properties. A frozen DSL reader exposed the partial tables without requiring a complete callable index. Seven changes to method and property coverage still passed the registry's declaration filters.

The incremental application and invalidation checks passed with and without the mutation. Comparing public reports by phase exposed the missing `memberFunctions` warning on the initial build, query refresh and clean rebuild. The ancestor edit remained warning-free. Count both K2 iterations in the edit process.

One shared output group pointed to 15 access checks. Each mutant added warnings for ordinary generic functions and properties. Two also lost a required getter warning. Full and clean values agreed, with five expected REPORT and STRICT sites in both optimization modes.

## Reproduce

From this branch, point `archive` at the absolute path to the intact `compiler-1777` evidence. The report retains individual IDs, locations, operators, JVM descriptors, per-input results and unused profiles.

```bash
tool="$PWD/integration/compiler_survivors.py"
residual="$PWD/integration/compiler_residual.py"
frozen=$(mktemp -d)
git archive 1777b518 | tar -xf - -C "$frozen"
pins=( --archive "$archive"
  --id 98c60f5a8bc54dedc61a5101629e723a25c875edbb364938aa4769dbfb5ff21b
  --plan-id ebeca34acfd7f3b06c7b90ac4bf37a3b12b105c4f188342fe064c433497d038d
  --results-sha 87ca1334f7f4b47edaa38c84ecfab8d8878147b9a1b4593b54fadf81175cf267
  --summary-sha 74fa6885eaea1d3d08e4d29a30bd88b7ead6f2bf20712fa4842a1681725046df )
(cd "$frozen" && python3 -I -B "$tool" "${pins[@]}" --out "$frozen/gaps.json")
# Set compiler to the original control bundle's compiler directory. Use local mutationInputs for ASM.
python3 integration/compiler_branch_paths.py --compiler "$compiler/compiler.jar" --plan "$compiler/plan.json" \
  --plan-id ebeca34acfd7f3b06c7b90ac4bf37a3b12b105c4f188342fe064c433497d038d \
  --gaps "$frozen/gaps.json" --out "$frozen/branches.json"
```

Use an absolute `compiler` path and JDK 17. Save the last output line of the first launch as `digest` independently of the trial directory. My local pin was `d682b978824ee2da5f77f802d1b70460b25b047c7df7b33189005130e7ccd830`.

```bash
repeat_inputs() (
  cd "$frozen" && python3 -I -B "$residual" "${pins[@]}" --compiler "$compiler" \
    --out "$frozen/residual" --remaining 2 --max-passes 2 "$@"
)
repeat_inputs
repeat_inputs --check "$digest"
```

Rebuild `bfa9f160` with the [JAR and classpath setup](../integration/compiler_oracles/alternatives.md#dispatcher) and use fresh output directories. IDs select experiments only. For a different compiler rebuild the inventory.

```bash
inherited=( 0ebe8985d4d4488c33e8dd21 c16bf7a55f444786116736da a6a37b62f28e0b20d9b75ab2
            39d0e748e6722a06e5f2ba00 b036f518d7a1574a37d8f019 243aec1fa5c9429c1e38344b fff445d81a30e998ad09b72a )
declared=( 2ba829443f72439a441c33d8 5c1026dede20ca2f520edcb5 b6fbd97f5e07d1be8efa42b4
           ba0afe819c1012ce784c6b01 d8ea1b64e7064643aff313cc f71476fec2b54febff098531 )
lookup=( 19b5b8a4beb1f30e67153fdb 212cde02727e2f0c730e0b3b 38e559b58e6bc453adbe922e 7012a73dcfc3da93b54ed351
         9c9b233180dc8fdb3f3bb167 ef962ab79b60911dfef7dd69 f217aee41bd195189eb9d352 f2fecfa0e08919e35378e5b2 )
pilot() (
  set -e
  out=build/"$1"
  profile=$2
  shift 2
  cmd=(python3 integration/compiler_profile_shards.py --bundle "$out-control")
  id=$("${cmd[@]}" pack --fresh --jar "$jar" --shards 1 --hybrid 1 --profiles "$profile" --pilot-sites "$@")
  "${cmd[@]}" run --id "$id" --out "$out" --shard 0
  "${cmd[@]}" merge --id "$id" --out "$out"
)
pilot inherited-before slots "${inherited[@]}"
pilot inherited-after intersections "${inherited[@]}"
pilot inherited-read member-contract 243aec1fa5c9429c1e38344b
pilot declared-before slots "${declared[@]}"
pilot declared-after actions "${declared[@]}"
pilot lookup-before selectors "${lookup[@]}"
pilot lookup-after exact-lookup "${lookup[@]}"
# Exclude the first eight and the six MemberLookupFusion IDs in the original 11-site pilot.
more=( $(python3 - "$frozen/gaps.json" "${lookup[@]}" <<'PY'
import json, sys
excluded = set(sys.argv[2:]) | {
    "1a2fd4186964d16492d91b65", "3a691cfd4c57b9fe08d35561", "73c540176b3cba85267547d2",
    "dca3156b87df79c76b166abe", "e51b4e4502cd29f25b9bd87b", "f54805126d913168fafc2992",
}
for row in json.load(open(sys.argv[1]))["sites"]:
    if ("MemberLookupFusion.kt:" in row["source"][0] and row["id"] not in excluded
            and row["outcomes"] == ["survived"] and "selectors" in row["trials"]):
        print(row["id"])
PY
) )
pilot fusion-before selectors "${more[@]}"
pilot fusion-after exact-lookup "${more[@]}"
pilot no-predicate related 38e559b58e6bc453adbe922e
for profile in intersections exact-lookup
do
  python3 integration/compiler_oracle_modes.py --jar "$jar" --out "build/modes-$profile" "$profile"
done
```

For the refreshed pilots, start with a clean `dd535102` checkout and reuse the `pilot` function above. Rebuild the compiler and inputs there. Run the history baseline before overlaying the fixture changes from this branch. Verify the plan ID before combining results.

```bash
pilot history-before java-history 532ef5ee3f7d1ab155fcd4f1
# Set branch to the absolute path of this worktree.
git -C "$branch" archive HEAD integration/compiler_oracles 'integration/compiler_profile*.py' \
  integration/compiler_oracle_modes.py | tar -xf -
pilot history-after java-history 532ef5ee3f7d1ab155fcd4f1
python3 integration/compiler_campaign.py plan --jar "$jar" --out build/inventory --population full
family() {
  python3 - "$1" "$2" <<'PY'
import json, pathlib, sys
for s in json.load(open("build/inventory/plan.json"))["sites"]:
    paths = {pathlib.Path(t["path"]).stem for t in s["targets"].values()}
    if s["scope"] == "body" and paths == {sys.argv[1]} and s["method"] == sys.argv[2]:
        print(s["id"])
PY
}
views=( $(family TypeAnalyzer readOnlyClass) )
pilot views-before hierarchy "${views[@]}"
pilot views-after collection-views "${views[@]}"
access=( $(family CallableModifiers accessBits) )
pilot grants-before accessors "${access[@]}"
pilot grants-after access-grants "${access[@]}"
origins=( $(python3 - "$frozen/gaps.json" <<'PY'
import json, pathlib, sys
for r in json.load(open(sys.argv[1]))["sites"]:
    if (pathlib.Path(r["source"][0].split(":")[0]).stem in {"IndexScope", "LiteralAnalyzer", "CallableOperations"}
            and any(d["hint"] == "calls_or_warnings" for d in r["report_deltas"].values())):
        print(r["id"])
PY
) )
pilot origins-before derivations "${origins[@]}"
pilot origins-after origin-queries "${origins[@]}"
pilot business-base migration 76b2051271fe260638e5a746
pilot owned-after owned 76b2051271fe260638e5a746
registry=( 0fa0011ac0bfa4f3c64c63ff 061251d51756b37b017d3fc5 a480a98982c6f736905362ee
           28e9a8b44e90d33580c53d45 a271e5f1033d6b1af20f7116 2609e1876004100adf1040f0
           55137cb61883abb253be1dad 6810986d885e826874121345 fe465e11035ac16a5bae1fb6 )
pilot registry-before member-contract "${registry[@]}"
pilot registry-after route-registry "${registry[@]}"
detached=( $(python3 - "$frozen/gaps.json" <<'PY'
import json, sys
rows = json.load(open(sys.argv[1]))["sites"]
key = next(r["paired_output"] for r in rows if r["id"] == "dfa91b477a2d33fc757f84ae")
assert key
print(*(r["id"] for r in rows if r["paired_output"] == key))
PY
) )
pilot detach-before accessors "${detached[@]}"
pilot detach-after detached-rows "${detached[@]}"
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-detached detached-rows
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-views collection-views
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-access access-grants
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-origins origin-queries
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-owned owned
```

For the primary workstream, finish the four-input replay before scheduling another full run. Use fresh `--profiles jvm suite --hybrid 4 --shards 48` controls on one integrated revision, then merge with `--gate`. Preserve the 85% threshold and every body. Pilot gains cannot predict the full score.
