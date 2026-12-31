# Reproduce paired compiler pilots

Use the [frozen evidence](campaign-history.md#reproduce) for `$frozen/gaps.json`. Set `branch` to the absolute path of this checkout. Run these Bash examples in clean checkouts of the revisions shown. Keep the independent bundle IDs and raw results for [comparison](alternatives.md#compare-targeted-pilots).

## Historical controls

Use Linux x64 Temurin 17.0.21.1+2 and the variables from [replay](campaign-history.md#reproduce). The lists for [1777b518](1777b518.tsv), [646b0741](646b0741.tsv) and [33c60d07](33c60d07.tsv) record the fixture revision, run, requested profile, K2 launches, elapsed seconds, raw credits, zero-based slots and an optional hybrid limit (default 1). Slots only select trials on the pinned inventory. Include `lite` to preserve the adapter classpath. Hybrid routing may select it on a shared hit. The final comparison verifies every raw archive, separates previously earned credit and counts each site once.

```bash
set -eo pipefail
work=$(mktemp -d)
cd "$work"
case "$campaign" in
  1777b518) compiler_id=80bf74bea75d412bd5f6ec65d693955e682223aeb657461a2acba9e8aad12039 ;;
  646b0741) compiler_id=c09e26794adfe46b3ae343faf02bf5af193827ab8ef86153ed427cca4e046cee ;;
  33c60d07) compiler_id=9110e9c1116cd58528eb83e82957fab86221ef50945ab8423742d3e992366651 ;;
  *) exit 2 ;;
esac
PYTHONPATH="$frozen/integration" python3 - "$compiler" "${pins[5]}" "$compiler_id" <<'PY'
import json, pathlib, sys
from compiler_mutation.plan import digest
from compiler_shards import restore
root = pathlib.Path(sys.argv[1])
plan, _, _, paths = restore(root, sys.argv[3])
assert digest(plan) == sys.argv[2]
pathlib.Path("sites").write_text("\n".join(plan["selected"]) + "\n")
for group in ("inputs", "adapters"):
    config = {v: {name: cp for name, cp in row.items()
                  if (name in {"compiler", "dsl", "full", "runtime"}) == (group == "inputs")}
              for v, row in paths.items()}
    pathlib.Path(group + ".json").write_text(json.dumps(config))
PY
mapfile -t sites < sites
after=()
archives=("$archive")
while read -r rev label profile launches seconds credits slots limit; do
  [[ $rev == revision ]] && continue
  src=$work/src-$rev
  if [[ ! -d $src ]]; then
    mkdir "$src"
    git -C "$branch" archive "$campaign" | tar -xf - -C "$src"
    git -C "$branch" archive "$rev" integration/compiler_oracles integration/binary-members \
      'integration/compiler_profile*.py' integration/compiler_audit.py integration/compiler_oracle_modes.py | tar -xf - -C "$src"
  fi
  cd "$src"
  out=$work/$label
  ids=()
  for i in ${slots//,/ }; do ids+=("${sites[i]}"); done
  cmd=(python3 integration/compiler_profile_shards.py --bundle "$out-control")
  id=$("${cmd[@]}" pack --fresh --jar "$compiler/compiler.jar" --inputs "$work/inputs.json" --adapters "$work/adapters.json" \
       --profiles "$profile" lite --shards 1 --hybrid "${limit:-1}" --pilot-sites "${ids[@]}")
  "${cmd[@]}" run --id "$id" --out "$out" --shard 0
  "${cmd[@]}" merge --id "$id" --out "$out"
  results=$(sha256sum "$out/profile-results.json" | cut -d' ' -f1)
  summary=$(sha256sum "$out/summary.json" | cut -d' ' -f1)
  after+=( --after "$src" "$out" "$id" "$results" "$summary" )
  archives+=("$out")
done < "${runlist:-$branch/integration/compiler_oracles/$campaign.tsv}"
python3 -I -B "$branch/integration/compiler_pilot_deltas.py" --plan-id "${pins[5]}" \
  --campaign "$frozen" "$archive" "${pins[3]}" "${pins[7]}" "${pins[9]}" "${after[@]}" --out "$work/deltas.json"
```

### Check the four-input schedule

For a full campaign alone, use the [archived checkout and pins](campaign-history.md#reproduce) from the repository root. This verifies every shard before applying the current input priorities. Use the same budget on both sides when comparing schedules. No new score is assigned.

```bash
python3 integration/compiler_route_review.py --hybrid 4 \
  --campaign "$frozen" "$archive" "${pins[3]}" "${pins[5]}" "${pins[7]}" "${pins[9]}" \
  --out "$frozen/schedule.json"
```

For a comparison including pilots, use the same shell as the independent replay and keep the archives in replay order. The review rechecks the ledger pins and control coverage. It runs the current planner on the union of measured profiles, then lists sites where no previously detecting input would run. Empty status lists mean untried pairs. Mixed results flag a repeated name whose outcome or credit changed, for example after a fixture repair.

```bash
python3 "$branch/integration/compiler_route_review.py" --hybrid 4 \
  --replay "$work/deltas.json" "$(sha256sum "$work/deltas.json" | cut -d' ' -f1)" \
  --archives "${archives[@]}" --out "$work/routing.json"
```

Treat omissions as candidates for new paired trials. A replacement could detect the same fault. Fixture revisions, coverage and even the production inventory can change between campaigns.

### Select inputs across revisions

Use the same Bash session for both campaigns. Set `runlist` before each historical replay to reproduce the original selections. Unset it for full lists. A later replay excludes newly detected sites. For campaigns without follow-ups use the verified `gaps.json` instead of `deltas.json`.

```bash
# Before running the historical controls above
runlist=$(mktemp)
case "$campaign" in
  1777b518) head -n 56 "$branch/integration/compiler_oracles/$campaign.tsv" >"$runlist" ;;
  646b0741) head -n 49 "$branch/integration/compiler_oracles/$campaign.tsv" >"$runlist" ;;
esac
# After verification of the historical controls
replay=("$compiler/plan.json" "$archive" "$work/deltas.json" "$(sha256sum "$work/deltas.json" | cut -d' ' -f1)")
case "$campaign" in
  1777b518) three=("${replay[@]}") ;;
  646b0741) four=("${replay[@]}") ;;
esac
# Once both arrays are ready
python3 "$branch/integration/compiler_cross_plan.py" --source "${three[@]}" --target "${four[@]}" --out to-four.json
python3 "$branch/integration/compiler_cross_plan.py" --source "${four[@]}" --target "${three[@]}" --out to-three.json
```

The tool only proposes inputs. It matches JVM method descriptors and each method's complete set of mutation operators, opcodes, source paths and instruction offsets on both K2s. Of 3,423 shared positions, 3,374 met this condition. It excluded a coincident offset after the Java enhancement checks in `slotType` changed. Another 49 shared IDs refer to different positions. Matching positions cannot prove equivalent behavior. Check paired coverage again and replay every proposed trial on the target.

For the first `33c60d07` selection, rebuild the `three` and `four` arrays with 71 and 61 lines including the headers. Use the original `33c60d07` survivor report as the target. Of 3,629 positions shared with `646b0741`, 3,534 matched the whole method. Another 97 IDs pointed to different positions.

```bash
# In the same session, after replaying the original 33c60d07 evidence
five=("$compiler/plan.json" "$archive" "$frozen/gaps.json" "$(sha256sum "$frozen/gaps.json" | cut -d' ' -f1)")
python3 "$branch/integration/compiler_cross_plan.py" --source "${four[@]}" --target "${five[@]}" --out four-to-five.json
python3 "$branch/integration/compiler_cross_plan.py" --source "${three[@]}" --target "${five[@]}" --out three-to-five.json
```

## 3,822 bodies

Rebuild `bfa9f160` with the [JAR and classpath setup](alternatives.md#dispatcher) and use fresh output directories. IDs select experiments only. For a different compiler rebuild the inventory.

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

## 3,823 bodies

For the refreshed pilots, start with a clean `dd535102` checkout and reuse the `pilot` function above. Rebuild the compiler and inputs there. Run the history baseline before overlaying the fixture changes from this branch. For plans before `fccd5223`, keep the original single-threshold grader alongside the original census launcher. Verify the plan ID before combining results.

```bash
pilot history-before java-history 532ef5ee3f7d1ab155fcd4f1
git -C "$branch" archive HEAD integration/compiler_oracles 'integration/compiler_profile*.py' \
  integration/compiler_oracle_modes.py | tar -xf -
git -C "$branch" archive 00f06be4 integration/compiler_profile_{grade,routes,shards}.py | tar -xf -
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
arrays=( 73f71d41f11ed8d755d7e066 a6582cd0af6a0feb91ee5766 6968d79abcf340f8ec83b883 0b8775fb40399331c564f536
         0521eacd3d2522b04aedbb02 4fb1bf500d7683f6f2b7d19f 38588f19e852dbcaa932de7a a2ac70e2712f3a094e69a93f )
labels=( 3a95bc8beab0335df5c7cf75 603f28d0111c494bcecafa9c )
pilot ann-before array-roles "${arrays[@]}"
pilot ann-labels-before class-queries "${labels[@]}"
pilot keys-after annotation-keys "${arrays[@]}" "${labels[@]}"
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-keys annotation-keys
```

### Additional selections on macOS ARM64

Use the `pilot` function above. In each checkout, rebuild `build/inventory` with `compiler_campaign.py plan --population full` as above. Before resolving any slot, verify its complete plan digest. Use Bash 4 or later.

```bash
select_plan() {
  local plan=build/inventory/plan.json
  PYTHONPATH=integration python3 - "$plan" "$1" <<'PY'
import json, sys
from compiler_mutation.plan import digest
assert digest(json.load(open(sys.argv[1]))) == sys.argv[2]
PY
  mapfile -t selection < <(python3 -c 'import json,sys; print(*json.load(open(sys.argv[1]))["selected"],sep="\n")' "$plan")
}
at_slots() {
  local label=$1 profile=$2 i
  local -a ids=()
  shift 2
  for i in "$@"; do ids+=("${selection[i]}"); done
  pilot "$label" "$profile" "${ids[@]}"
}
set -e
select_plan f7c9cfbccdf53e694df2c20f9a467ba656068618bc9ed2cc34811aca4c76e0fa
basics=( 598 947 1112 1225 1628 1728 1849 2292 2377 2451 2482 2847 2888 2994 3355 3790 3813 )
parents=( 156 207 220 835 1263 1686 1755 1788 1868 2376 2944 3131 3522 3563 )
at_slots detached-basics accessors "${basics[@]}"
at_slots detached-parents parent-shapes "${parents[@]}"
at_slots detached-actions actions 931
at_slots detached-again detached-rows "${basics[@]}" "${parents[@]}" 931
checks=( 589 1492 2359 2450 3196 )
at_slots anno-base array-roles "${checks[@]}"
at_slots anno-public class-queries "${checks[@]}"
legacy=( 155 337 997 1349 1576 1600 2052 2335 2742 3001 3439 )
at_slots legacy17-base array-roles "${legacy[@]}"
at_slots legacy17-keys annotation-keys "${legacy[@]}"
```

For the same compiler and dependencies on BellSoft 21.0.13.1+5, rebuild the inventory using that host and keep a separate result directory.

```bash
select_plan 35c9cd0dc8ab6e4e0f71dddc22ff621644351d7d6d604187f96b3ddd022fc2bc
at_slots legacy21-base array-roles 58 "${legacy[@]}"
at_slots legacy21-keys annotation-keys 58 "${legacy[@]}"
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-keys21 annotation-keys
```

### Linux controls

Use the same `dd535102` setup on Linux x64 and Temurin 17.0.21.1+2. Compare these pilots separately.

```bash
members=( ac59d32404d1ac38d15a940e 80fa6a5b73bac9df6c10663f ce95de78c00ab4ad4420481b 2175f5e83b1028673d1f2511
           f3e54cc7a1e24d5234a1f1db f43432fd9288a6c79266cdbb 0f2fc8d3e66643d87a154893 fc8b8edcecc2fbe1013ff185
           bd5b09d2579d1fc8d4ead2bd c44cf75f73a4cf4175437e6f c8af52f3f25e04f368aeca4d d7a095460b0aabafccf1821e )
ctors=( 00aa0efe4023e06f02651ce1 04858f7dabd920bb404d4067 37b514781d68aa91c615501a a6997d3720d5e8f3a3ea9407 )
binding=f242fc0da51557d759b7cf26
pilot unindex-related related "${members[@]}"
pilot unindex-ctor class-queries "${ctors[@]}"
pilot unindex-bindings bindings "$binding"
pilot unindex-after unindexed-members "${members[@]}" "${ctors[@]}" "$binding"
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-unindexed unindexed-members
receivers=( 1974629455b3b8c05e065b45 8ba1bbf5d7fb1c1cd73bf21d 91f6eb276396678852c9cf58
            a5db4fc292257e01a78f3666 c9b18334b2625dada35e59d8 )
pilot statics-before reified "${receivers[@]}"
pilot sink-final static-receiver "${receivers[@]}"
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-sink static-receiver
defaults=( 0688b41c29341c41b74514ec 0e733f06453f0fd780dc2d3d 1894d005955104b0eb324737 22d7a0085932973d4e20629f
           307e02dc10c0a1d5f17ef117 311f2c9724601d7e625574b2 3e309162fdda2a167b64cf06 76057840e1e999928a00e4d7
           765795523cde282eb9a97d38 76ac6e1b0c72051d0d6e1ce7 7a16b994c641d1425504498e a01ac504ec126e5935f40911
           a64957a6d917dc59d6349066 a8b96721cfaf7c298730d09e ceee8fe9a7cfe4da5431d554 dc827e8544ac6ed2f142ec75
           f354e88b529a55ac6626b2c0 f876b578088e39f8daa9b280 f97871bc0a4fda0dcfeb473a )
pilot nested-foreign foreign-defaults "${defaults[@]}"
pilot nested-first nested-defaults "${defaults[@]}"
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-defaults nested-defaults
```

## 3,930 bodies

Use the `0b8cc162` compiler with this branch's fixtures as above. Reuse `pilot` and the pinned `$frozen/gaps.json`.

```bash
select_sites() {
  python3 - "$frozen/gaps.json" "$@" <<'PY'
import json, pathlib, re, sys
path, source, methods, *failed = sys.argv[1:]
for r in json.load(open(path))["sites"]:
    if pathlib.Path(r["source"][0].split(":")[0]).stem != source or not re.fullmatch(methods, r["method"]):
        continue
    if failed and r["failed_application_reports"].get(failed[0], {}).get("hint") != "calls_or_warnings":
        continue
    print(r["id"])
PY
}
markers=( $(select_sites IndexScope 'markerOrClass|hasOnlyMarkerInterfaces') )
other=a4588ec0195d6fa54008cf63
pilot marker-base scope ${markers[@]/$other/}
pilot marker-replaced replacement ${markers[@]/$other/}
pilot marker-java java-owners "$other"
pilot marker-edges marker-edges "${markers[@]}"
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-marker marker-edges
dispatch=( $(select_sites ReflectionRecognizer 'signature|classifierName|belongsTo' dispatch) )
pilot dispatch-base dispatch "${dispatch[@]}"
factory=( $(printf '%s\n' "${dispatch[@]}" | grep -Ev '^(1693cf40|cda7c519|2e548237|8ad5f49d)') )
pilot dsl-after command-factory "${factory[@]}"
owners=( $(select_sites ReflectionRecognizer belongsTo dispatch) )
pilot dsl-owner command-factory "${owners[@]}"
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-factory command-factory
links=( $(select_sites ReflectionLowering 'analyzeLiteral|visitCall|resolve' links)
        $(select_sites QuerySpecialization specialize links) )
scope=( $(select_sites QuerySpecialization specialize scope) )
pilot hint-links links "${links[@]}"
pilot hint-scope scope "${scope[@]}"
first=( 0528a3c19f0c9206fdbcff6a 325decf7dac014f96f1e97e5 4993feaba59d62b560e71f90 51dfcc7caa36d63a742185ae )
rest=( $(printf '%s\n' "${links[@]}" | grep -Fxv -f <(printf '%s\n' "${first[@]}")) )
pilot hint-migration migration "${first[@]}" "${owners[@]}"
pilot hint-compat compatibility "${rest[@]}" "${scope[@]}"
select_plan 9bab4541b95b80cb16f7eb65cd340d16e0780bac1e1cc86d3f82e7c198a15615
parents=( 79 491 731 1675 2898 3529 )
at_slots gap-links links "${parents[@]}"
at_slots gap-compat compatibility "${parents[@]}"
```

### Linux file initialization

Use the same compiler on Linux x64 and Temurin 17.0.21.1+2.

```bash
top=( 2c820af66be83e8f74609843 7bbe5f6c3bf9726c38537654 98da2f45a102b33d94dd405a )
other=( 425af867710d85c6d4d7da51 67e05905d1d7dffccfe4864f a48b840dad24df70c7ecf454 b75c14fbc16c853445973269
        c7061a81d8d16278871e8994 e763295805f346d8e9f05cae a489c436a7f18f29cb9b1f6b )
pilot init-compound compound "${top[@]}"
pilot init-abstract abstract "${other[@]}"
pilot publish-final publish-order "${top[@]}" "${other[@]}"
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-publish publish-order
```

## 3,932 bodies

Use the `7ffb8acf` compiler with this branch's fixtures and mode checker on Linux x64 and Temurin 17.0.21.1+2.

```bash
creators=( 1b9b13852f7e8bc6bce2d5fa 1e91458f6162cc19505a6edc 24e181114e1a2ecbeb7a1e50 27d3185e95219e920e3c50a0
           2e5ceb6de28261652298c981 306982bb8b242c2425287329 458de0c1615a900915d96c45 52ebc7ba03124af30a8cf258
           847797b7000e46462522db23 912e9f27f25a16742ee9effc 925bc7d092480c4e705e9a96 d9401de70d40af16d4cdb62e
           e7acf950c4202ded0fbf2893 ead7be497c7e5bade70ecf1c ebb15c5399b4272240d254f7 fe7dd8a20a010f74ec494d74 )
extra=( 5c5905ccfa1dc663a49fbf4d 7a31b6f437f08ad772d5b235 b6bca41c955981dda47d9944 )
pilot creators-before private-table "${creators[@]}" "${extra[@]}"
pilot creators-after creator-rows "${creators[@]}"
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-creator-rows creator-rows
```

## 3,939 and 4,000 bodies

Reuse `select_plan` and `at_slots` with the macOS ARM64 JDK 17 setup above. Rebuild `build/inventory` for each compiler.

On `2ac754f6` run

```bash
select_plan 9fe5cd767e43f264c45998fb955a6ccd1ca174c92b81ee0ce108f6bee7bf0568
visibility=( 1483 1530 1803 2186 2478 2556 2763 3377 3411 )
at_slots vis-defaults defaults "${visibility[@]}"
at_slots vis-compat compatibility "${visibility[@]}"
```

On `187eae02` run

```bash
select_plan 8b2b09f6c6b36979b687b8f73415f146912ca822d46274f2975b8a92a5812a42
dependency=( 1 709 1405 1463 1543 2002 2774 3058 3130 3201 3421 3782 3800 3935 )
at_slots reject-previous creation-full "${dependency[@]}"
at_slots reject-only rejections "${dependency[@]}"
at_slots message-before arguments 726
at_slots message-after facade-keys 726
at_slots message-plain arguments 385 596 1050 2060 2414 3046 3900
at_slots message-bind bindings 268 505 535 1157 1627 1631 1998 2183 2487 2842 3021 3110 3149 3747
at_slots binary-facades facade-keys 268 385 505 535 596 1050 1157 1627 1631 1998 2060 2183 2414 2487 2842 3021 3046 3110 3149 3747 3779 3900
at_slots facade-handles handles 492 857
at_slots facade-abstract abstract 420 1881
at_slots source-returns source-keys 492 505 535 857 1157 1627 1881 2487 3021 3779 3900
for profile in rejections compatibility class-queries facade-keys source-keys; do
  python3 integration/compiler_oracle_modes.py --jar "$jar" --out "build/modes-$profile" "$profile"
done
```

On `1455d328` run

```bash
select_plan 4d9450ffa5286981f761bde58744f27368d8504aa640b56a362d42742fdc86cc
factories=( 53 92 1188 1958 2340 3608 3993 )
at_slots factory-links links "${factories[@]}"
at_slots factory-overloads factory-keys "${factories[@]}"
lookups=( 762 815 2239 2345 2722 )
at_slots retention-literal literals "${lookups[@]}"
at_slots retention-edited retention-history "${lookups[@]}"
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-factory-keys factory-keys
```

For the Java history regression, run `at_slots java-regression-base java-history 1293` with the observer at `7545f768` and `at_slots java-regression-retention java-history 1293` with retention support.

On `b7e63873` run

```bash
select_plan ab80d761ad63041fad772b343612ff7c6828bf9e02dde04b8e42ee089df8e262
tokens=( 42 49 112 372 563 623 713 887 1373 1953 2523 2648 2773 3152 3460 3784 3827 3884 )
at_slots generic-previous generic "${tokens[@]}"
at_slots generic-discovery generic-registry "${tokens[@]}"
metadata=( 61 259 1320 1328 1379 1497 1646 2990 3076 3104 3646 )
at_slots metadata-previous member-contract "${metadata[@]}"
at_slots metadata-discovery generic-registry "${metadata[@]}"
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-decoder generic-registry
direct=( 8 126 458 472 542 770 824 1267 1315 1352 1659 1879 1994 2052 2659 3015 3161 3554 3717 3738 3823 )
indexed=( 917 1041 1793 2608 2856 )
at_slots policy-previous array-roles "${direct[@]}"
at_slots policy-indexed indexed-layout "${indexed[@]}"
at_slots policy-live live-policy "${direct[@]}" "${indexed[@]}"
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-live live-policy
```

For `b7e63873` on Linux x64 and Temurin 17.0.21.1+2, compare the two prior inputs jointly.

```bash
select_plan 738d211b608d85ab4a04c472f492c06b9896db2198f47d5efac21e804813184b
shared=( 177 246 395 408 449 553 570 647 740 860 920 1215 1668 1708 1778 1959 1961
         2112 2210 2768 2945 2999 3071 3082 3126 3167 3498 3581 3616 3685 3842 3844 3990 )
at_slots shared-keys keys "${shared[@]}"
at_slots shared-abstract abstract 2000
at_slots shared-catalog catalog-keys "${shared[@]}" 2000
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-catalog catalog-keys
jobs=( 0 94 283 325 825 1139 1724 2724 3400 )
at_slots callbacks-control callbacks "${jobs[@]}"
at_slots callbacks-only job-binding "${jobs[@]}"
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-binding job-binding
at_slots policy-changing live-policy 8 472 824 1267 1315 2856 3161
```

On `a4d743e3` run

```bash
select_plan 7e431bd44118b0c117058e089ba950a0720b5fbc0f5562d42ed1f5b0a3417db3
schema=( 2 80 126 271 355 458 529 542 568 793 937 1219 1441 1659 1782 1793 1836 1879 2035 2318
         2600 2659 2898 3738 3757 3947 3965 )
at_slots schema-fixed indexed-layout "${schema[@]}"
at_slots schema-cold array-roles 1978 1994
at_slots schema-live schema-update "${schema[@]}" 1978 1994
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-schema schema-update
```

For `a4d743e3` on Linux x64 and Temurin 17.0.21.1+2, use the same Bash helpers.

```bash
select_plan d1d46da1a141064aaff7a20443d410e2103d5081086acb9314556d409a5ebcb2
sales=( 195 278 342 393 507 717 1062 1117 1650 1652 1736 1926 2206 2299
        2313 2428 2474 2475 2685 2848 2986 2997 3332 3336 3387 3573 3640 3644 )
at_slots ticket-previous handles "${sales[@]}" 1241 3024
at_slots ticket-fresh ticket-sales "${sales[@]}"
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-ticket ticket-sales
formats=( 368 503 715 800 829 886 988 1127 1827 2436 2530 2689 2780 2896 3113 3196 3209 3425 3679 )
at_slots formats-original columns "${formats[@]}"
at_slots formats-module module 1404
at_slots formats-reloaded message-formats "${formats[@]}" 1404
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-formats message-formats
at_slots schema-replaced schema-update 2 271 355 1441 1879 1994 2318
```

On `ca8c9627` run

```bash
select_plan 90d781a1b129f668bbfc2ca77381b098a42362a53304305aed8f903e010a5cb2
features=( 704 731 1523 2136 2573 )
at_slots feature-prior array-roles "${features[@]}"
at_slots feature-repeated feature-flags "${features[@]}"
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-feature feature-flags
at_slots settings-previous compound 362 727 952 1118 1146 1375 1513 1621 2626 2690 2965 3056 3625 3825 3886
at_slots settings-missing binary-slots 3697
at_slots settings-values settings 362 727 952 1118 1146 1375 1513 1621 2626 2690 2965 3056 3625 3697 3825 3886
```

For `ca8c9627` on Linux x64 and Temurin 17.0.21.1+2, compare the two prior inputs jointly.

```bash
select_plan 89d0f20a513fc20db61fa014f2a5c27a96b405d7e2e3e7871414ecc5d76f074a
at_slots flags-old class-queries 704 731 1532 1667 1828 1871 2136 2573 2915 3091 3293 3368 3637 3877
at_slots flags-binary array-roles 90 704 731 975 1523 1828 1871 2052 2136 2573 2915 3091 3212 3293 3368 3554 3717 3877
at_slots flags-joined feature-flags 90 704 731 975 1523 1828 1871 2136 2573 2915 3091 3212 3293 3368 3554 3717 3877
at_slots property-old compound 362 726 727 952 1118 1146 1375 1433 1513 1621 1628 2040 2451 2520 2626 2690 2908 2965 3023 3056 3203 3336 3372 3625 3708 3816 3825 3886 3900
at_slots property-missing binary-slots 3697
at_slots property-values settings 362 727 952 1118 1146 1375 1433 1513 1621 1628 2040 2451 2626 2690 2908 2965 3023 3056 3336 3372 3625 3697 3708 3825 3886 3900
at_slots property-types classes 727 952 1092 1375 1433 1513 2451 2520 2908 3023 3203 3708 3816
```

On `860f6e3c` keep its `integration/mutation.py` for the pinned plan. On each host overlay the current harness after building the compiler.

```bash
git -C "$branch" archive HEAD integration/compiler_oracles integration/binary-members \
  'integration/compiler_profile*.py' integration/compiler_audit.py integration/compiler_oracle_modes.py | tar -xf -
git -C "$branch" archive 00f06be4 integration/compiler_profile_{grade,routes,shards}.py | tar -xf -
```

On `860f6e3c` run

```bash
select_plan 3e7acdc9fa8a654b39cc1de2f1fb98dc0472921307860dd8c4e6c990ad681a1d
private=( 62 116 293 1271 1433 1554 1828 1871 1900 2084 2144 2166 2274 2290 2324 2520 2610 2750 2775 2820 2823 2830 3047 3164 3203 3212 3443 3816 3877 3891 )
at_slots private-defaults-old binary-slots "${private[@]}"
at_slots private-defaults-live published-defaults "${private[@]}" 975
at_slots private-defaults-verified published-defaults 62 116 293 1271 1900 2144 2166 2290 2324 2775 3047 3203 3443 3816 3891
methods=( 2758 3248 3565 3627 3767 3892 )
at_slots inherited-enums-old bindings "${methods[@]}"
at_slots inherited-enums-help commands "${methods[@]}"
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-mm-commands commands
at_slots ancestry-old hierarchy 81 406 859 953 1205 1561 1683 1694 1846 1912 1929 1980 2310 2343 2526 2578 2614 2718 2784 2821 2958 3099 3292 3473 3671 3681 3847 3955
at_slots ancestry-detailed packet-edges 81 859 953 1561 1683 1846 1912 1929 2526 2578 2614 2718 2821 3292 3473 3681 3847
at_slots ancestry-extra packet-edges 2343 3099
```

Separately check the unmodified help command using the six control outputs.

```bash
python3 - <<'PY'
import json, os, subprocess
from pathlib import Path
for version, cp in json.loads(Path("integration/compiler_mutation/build/inputs.json").read_text()).items():
    for mode in ("oracle", "enabled", "disabled"):
        classes = Path("build/modes-mm-commands") / version / "commands" / mode / "classes"
        paths = [str(classes), cp["runtime"], cp["dsl"]]
        if mode == "oracle":
            paths.append(cp["full"])
        help_text = subprocess.check_output(["java", "-Xverify:all", "-cp", os.pathsep.join(paths),
                                             "boundary.CommandsKt", "--help"], text=True).strip()
        print(version, mode, help_text)
        assert help_text == "[apply]"
PY
```

For `860f6e3c` on Linux x64 and Temurin 17.0.21.1+2, use the same functions.

```bash
select_plan edd876ef53acc6324f2d9b7a1226edfd79f5c2e93f5122e607bb9b1c9e7836c3
omitted=( 62 116 293 1271 1900 2144 2166 2290 2324 2775 3047 3203 3443 3816 3891 )
at_slots defaults-session binary-slots "${omitted[@]}"
at_slots defaults-final published-defaults "${omitted[@]}"
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-mm-modular published-defaults
methods=( 2758 3248 3565 3627 3767 3892 )
at_slots help-bindings bindings "${methods[@]}"
at_slots help-commands commands "${methods[@]}"
at_slots ancestry-first hierarchy 81 406 859 953 1205 1561 1683 1694 1846 1912 1929 1980 2310 2343 2526 2578 2614 2718 2784 2821 2958 3099 3292 3473 3671 3681 3847 3955
at_slots ancestry-rich packet-edges 81 406 859 953 1205 1561 1683 1694 1846 1912 1929 2310 2343 2526 2578 2614 2718 2784 2821 3099 3292 3473 3671 3681 3847
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-mm-packet-rich packet-edges
```

## 4,054 and 4,062 bodies

Use the compiler, sources and `integration/mutation.py` from the revision shown. Overlay the harness as for `860f6e3c` after the build.

On `a0735fb1` run

```bash
select_plan 8e2fc8f230b306e08c6987ca2ec6bbcc7e63cb231074927cabb4c4aa679d55fc
at_slots numbers-platform platform-types 47 121 358 906 924 979 1138 1327 1819 2027 2117 2326 2372 2405 2445 2710 2802 2951 3027 3169 3452 3607 3647 3751 3892 3895
at_slots numbers-narrow numeric-slots 47 121 358 889 906 924 979 1327 1819 2027 2117 2326 2372 2405 2445 2592 2710 2802 2951 3027 3169 3452 3607 3647 3751 3892 3895 4050
at_slots pair-guard-handles handles 23 60 93 98 193 257 267 328 345 682 835 945 1031 1125 1156 1172 1204 1248 1384 1512 1523 1616 1751 1777 1792 1900 2028 2116 2131 2232 2403 2556 2579 2630 2658 2737 2778 2811 2905 2964 3087 3130 3228 3301 3461 3470 3528 3549 3686 3712 3755 3854
```

For `a0735fb1` on Linux x64 and Temurin 17.0.21.1+2, use the same functions.

```bash
select_plan b108b66110495496de6f5c7728eb037691264e4b25e369a475f272aadd100382
at_slots boxing-before platform-types 99 121 289 332 358 589 836 906 979 1148 1741 1819 2027 2060 2372 2405 2445 2693 2710 2951 3384 3449 3452 3607
at_slots narrow-platform platform-types 47 924 1138 1327 2117 2326 2802 3027 3169 3647 3751 3892 3895
at_slots narrow-final numeric-slots 47 121 358 889 906 924 979 1327 1819 2027 2117 2326 2372 2405 2445 2592 2710 2802 2951 3027 3169 3452 3607 3647 3751 3892 3895 4050
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-nn-slots numeric-slots
```

On `6b0614a5` run

```bash
select_plan 384b28b3e13c960457b9357976b0c11a66dbecf3ca193cf8c062899d8f9074c4
at_slots portable-before portable-binary 102 307 339 664 699 771 1040 1112 1368 1780 1781 1836 1959 2581 2655 3541 4013
at_slots portable-tags-test portable-tags 102 307 339 664 699 771 1040 1112 1368 1780 1781 1836 1959 2581 2655 3541 4013
at_slots tags-x-before portable-binary 244 362 392 1494 1588 2380 3289 3293 3471 3584 3953 3985
at_slots tags-x-check portable-tags 244 362 392 1494 1588 2380 3289 3293 3471 3584 3953 3985
at_slots bounds-source java-arrays 5 254 370 480 697 832 1058 1061 1166 2036 2195 2549 2624 2777 2914 2975 3018 3176 3193 3613 3870
at_slots bounds-new java-bounds 5 254 370 480 697 832 1058 1061 1166 2036 2195 2549 2624 2777 2914 2975 3018 3176 3193 3613 3870
```

For `6b0614a5` on Linux x64 and Temurin 17.0.21.1+2, use the same functions.

```bash
select_plan 7b6c5e9a8c4a83322c2542f58395ae7f5590f5278f85691e8a07c914bd29a85e
at_slots portable-before portable-binary 102 307 339 664 699 771 1040 1112 1368 1780 1781 1836 1959 2581 2655 3541 4013
at_slots portable-tags-test portable-tags 102 307 339 664 699 771 1040 1112 1368 1780 1781 1836 1959 2581 2655 3541 4013
at_slots help-hints commands 342 481 757 887 1448 1634 1754 2182 2737 3215 3653 3938 3952
at_slots packet-hints packet-edges 342 481 757 887 1448 1754 2182 2737 3653
at_slots features-hints feature-flags 342 481 757 887 980 1448 1754 2182 2737 3653 3938
at_slots tags-extra-original portable-binary 244 362 392 1494 1588 2380 3289 3293 3471 3584 3953 3985
at_slots tags-extra-views portable-tags 244 362 392 1494 1588 2380 3289 3293 3471 3584 3953 3985
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/quiet-oo-catalog catalog
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/quiet-oo-portable portable
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/quiet-oo-portable-views portable-views
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/quiet-oo-portable-factories portable-factories
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/quiet-oo-portable-tags portable-tags
at_slots bounds-previous java-arrays 5 254 370 480 697 832 1058 1061 1166 2036 2195 2549 2624 2777 2914 2975 3018 3176 3193 3613 3870
at_slots bounds-case java-bounds 5 254 370 480 697 832 1058 1061 1166 2036 2195 2549 2624 2777 2914 2975 3018 3176 3193 3613 3870
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-oo-bounds java-bounds
at_slots facts-receiver receiver-types 112 114 194 327 363 544 635 828 1072 1214 1225 1437 1539 1545 1708 1789 1852 1913 2245 2356 2428 2574 2764 2938 3327 3404 3435 3536 3605 4017
```

On `5b9c8415` run

```bash
select_plan d104c5df186a3dd1bf728eafe371ff600bdc16b9f047f8e723b38ac9a5828631
at_slots bounds-refresh-original java-arrays 5 252 362 470 687 818 1048 1050 1161 2033 2195 2557 2629 2782 2921 2980 3021 3178 3195 3620 3875
at_slots bounds-refreshed java-bounds 5 252 362 470 687 818 1048 1050 1161 2033 2195 2557 2629 2782 2921 2980 3021 3178 3195 3620 3875
at_slots triple-callback callbacks 101 925 3466
at_slots triple-ledger ledger-totals 101 925 3466
at_slots access-control access-grants 399 507 594 643 744 769 874 1015 1400 1426 1441 1557 1581 1630 1636 1673 1939 2182 2319 2363 2436 2743 3005 3218 3297 3444 3654 3660 3671 3956
at_slots access-lock revoked-defaults 399 507 594 643 744 769 874 1015 1400 1426 1441 1557 1581 1630 1636 1673 1939 2182 2319 2363 2436 2743 3005 3218 3297 3444 3654 3660 3671 3956
```

For `5b9c8415` on Linux x64 and Temurin 17.0.21.1+2, use the same functions.

```bash
select_plan d2014858c86876f8101810bc1ea75907a06e84d83d9d8b66b9a69df6dadf105e
at_slots totals-baseline callbacks 0 39 101 305 348 351 385 404 554 570 596 626 674 675 730 840 845 925 1020 1094 1156 1171 1275 1616 1684 1690 1691 1762 2082 2199 2291 2314 2368 2423 2457 2506 2640 2722 2787 2844 2916 2917 2924 2938 3071 3107 3204 3298 3466 3571 3765 3861
at_slots totals-triples ledger-totals 39 101 305 348 351 385 404 533 554 570 596 626 674 675 730 840 845 863 925 1020 1094 1156 1171 1275 1616 1684 1690 1691 1762 2082 2199 2291 2314 2368 2423 2457 2506 2640 2722 2844 2916 2917 2924 2938 3071 3107 3204 3298 3412 3466 3571 3765 3861 3990
at_slots triples-static static-receiver 101 925 3466
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-pp-triples ledger-totals
at_slots access-previous access-grants 399 507 594 643 744 769 874 1015 1400 1426 1441 1557 1581 1630 1636 1673 1939 2182 2319 2363 2436 2743 3005 3218 3297 3444 3654 3660 3671 3956
at_slots access-revoked revoked-defaults 399 507 594 643 744 769 874 1015 1400 1426 1441 1557 1581 1630 1636 1673 1939 2182 2319 2363 2436 2743 3005 3218 3297 3444 3654 3660 3671 3956
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-pp-revoke revoked-defaults
```

On `8727f323` run

```bash
select_plan a8ec76c738d5ef3d0964945c63235fb299bc84471322939bc6a67369265df65c
at_slots draft-old publish-order 1724 2018 2091 2153 3201 3381 3475 3967
at_slots draft-card delivery-draft 1724 2018 2091 2153 3201 3381 3475 3967
at_slots draft-early publish-order 554 626 730 845 912 1068 1074 1094 1156 1253 1320 1491 1649 1690 2368 2423 2426 2457 2633 2844 2916 2924 3071 3571 3872
at_slots draft-more delivery-draft 554 626 730 845 912 1068 1074 1094 1156 1253 1320 1491 1649 1690 2368 2423 2426 2457 2633 2844 2916 2924 3071 3571 3872
```

For `8727f323` on Linux x64 and Temurin 17.0.21.1+2, use the same functions.

```bash
select_plan 41dad5ce772425ffc811ef6e56db0a73bbc2e1d7e92fcb96c6f05a5441055f17
at_slots draft-previous omissions 554 626 730 845 912 1068 1074 1094 1156 1253 1320 1491 1649 1690 1724 2091 2153 2368 2423 2426 2457 2633 2844 2916 2924 3071 3201 3256 3381 3390 3475 3511 3571 3872 3967
at_slots draft-publish publish-order 554 626 730 845 912 1068 1074 1094 1156 1253 1320 1491 1649 1690 1724 2018 2091 2153 2368 2423 2426 2457 2633 2844 2916 2924 3071 3201 3381 3475 3571 3872 3967
at_slots draft-local delivery-draft 554 626 730 845 912 1068 1074 1094 1156 1253 1320 1491 1649 1690 1724 2018 2091 2153 2368 2423 2426 2457 2633 2844 2916 2924 3071 3201 3381 3475 3571 3872 3967
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-qq-draft delivery-draft
```

For the two blocks below use the updated `access-grants` inputs except on the last line of each block. Run that line with the original inputs at `a0a6471b` in a clean checkout. Expect the original merge to exit nonzero on two harness errors. Pin both raw result files for replay even in that case.

On `a0a6471b` run

```bash
select_plan 64f9224f8b6d3cdb8fb76a4e6bae2cb3afceb870613572aaab308cc3e92d15e6
at_slots access-complete access-grants 585 1153 3238 3243 3264 3811 4106 4166
at_slots access-bits access-grants 206 1200 1225 1652 2451 2658 2886 2946 3026 3276 3758 3786
at_slots access-format access-grants 206 585 1153 1200 1225 1652 2451 2658 2886 2946 3026 3238 3243 3264 3276 3758 3786 3811 4106 4166
```

For `a0a6471b` on Linux x64 and Temurin 17.0.21.1+2, use the same functions.

```bash
select_plan b54f4b94df21b1168d89632ce513f6d7947caffb21dec08668b3a57b05addfcd
at_slots delivery-before publish-order 103 259 365 497 616 692 1057 1176 1238 1344 1431 1564 1849 2053 2110 2197 2215 2279 2382 2418 2437 2455 2484 2519 2737 2753 2795 2819 3076 3132 3232 3492 3493 3526 3555 3557 3667 3893 3915 3995 4077 4151
at_slots delivery-review delivery-draft 103 259 365 497 616 692 1057 1176 1238 1344 1431 1564 1849 2053 2110 2197 2215 2279 2382 2418 2437 2455 2484 2519 2737 2753 2795 2819 3076 3132 3232 3492 3493 3526 3555 3557 3667 3893 3915 3995 4077 4151
at_slots access-observed access-grants 206 585 1153 1200 1225 1652 2451 2658 2886 2946 3026 3238 3243 3264 3276 3758 3786 3811 4106 4166
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-rr-access access-grants
at_slots access-unframed access-grants 206 585 1153 1200 1225 1652 2451 2658 2886 2946 3026 3238 3243 3264 3276 3758 3786 3811 4106 4166
```

On `8f5f62db` run

```bash
select_plan 9b75a13894555ed623b5be86e5df6ea7d016ce2b8022b7a4e89cbcc2e95480af
at_slots mail-baseline enum-layers 60 146 157 250 469 783 843 891 976 1335 1452 1634 1708 1739 1740 1776 1831 1875 1961 2062 2222 2260 2347 2422 2536 2786 2840 2973 2980 2986 3070 3157 3168 3234 3236 3545 3569 3713 4136
at_slots mail-members member-contract 14 23 60 146 157 250 261 469 783 843 891 1164 1270 1308 1335 1452 1634 1708 1739 1740 1776 1786 1831 1875 1961 2062 2222 2260 2347 2390 2422 2536 2553 2668 2786 2840 2897 2973 2980 2986 3070 3088 3157 3168 3234 3236 3545 3569 3713 4136
at_slots mail-values mail-annotations 14 23 60 146 157 250 261 469 783 843 891 976 1164 1270 1308 1335 1452 1634 1708 1739 1740 1776 1786 1831 1875 1961 2062 2222 2260 2347 2390 2422 2536 2553 2668 2786 2840 2897 2973 2980 2986 3070 3088 3157 3168 3234 3236 3545 3569 3713 4136
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-ss-mail mail-annotations
at_slots mail-extra mail-annotations 111 516 658 1989 2239 2407 3196 3583
at_slots mail-older enum-layers 506 516 606 658 892 988 1189 1460 1989 2239 2411 2715 2757 2941 3012 3196 3556 3583 3963 4040
at_slots post-reads post-arguments 14 261 516 658 843 1164 1308 1786 1831 2222 2239 2260 2897 3088 3157
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-ss-post post-arguments
# Use the original 8f5f62db observer for marks-schema and policy-joined.
at_slots marks-schema schema-update 94 110 265 308 2329 3716 3884 3927 4036 4233
at_slots policy-joined live-policy 9 523 867 1414 3077 3406
# Recompile the same selections with independent library outputs.
at_slots marks-isolated schema-update 94 110 265 308 2329 3716 3884 3927 4036 4233
at_slots policy-alone live-policy 9 523 867 1414 3077 3406
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-ss-header schema-update
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-ss-policy live-policy
at_slots marks-detached release-marks 14 23 111 146 157 261 606 1270 1460 1708 1831 1989 2390 2553 2668 2897 2978 2980 3157 3196 3569 3583
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-ss-release release-marks
```

For `8f5f62db` on Linux x64 and Temurin 17.0.21.1+2, use the same functions.

```bash
select_plan ba5fe2fefaa5c403bc8de0c4537dc125a344529a1c6c02c04137fa24fb6f42a6
at_slots mail-prior member-contract 23 146 157 469 891 1335 1634 1708 1740 1786 1961 2222 2260 2390 2536 2553 2668 2840 2897 2980 2986 3088 3569
at_slots mail-check mail-annotations 23 146 157 469 891 976 1335 1634 1708 1740 1786 1961 2222 2260 2390 2536 2553 2668 2840 2897 2980 2986 3088 3569
at_slots post-reads post-arguments 14 261 516 658 843 1164 1308 1786 1831 2222 2239 2260 2897 3088 3157
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-ss-mail mail-annotations
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-ss-post post-arguments
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-ss-header schema-update
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-ss-policy live-policy
at_slots mail-older enum-layers 506 516 606 658 892 976 988 1189 1460 1989 2239 2411 2715 2757 2941 3012 3196 3556 3583 3963 4040
at_slots mail-tags mail-annotations 111 516 658 1989 2239 2407 3196 3583
at_slots marks-check release-marks 111 606 1460 2978
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-ss-release release-marks
```

On `7ea2dacc` run

```bash
select_plan 0a292b483a07ec3e03b77616c00e79fdb765eb23dda3d83b8713fc7f547984ed
at_slots service-baseline class-queries 48 119 370 423 652 695 888 1112 1123 1128 1245 1279 1501 1563 1601 1836 2205 2517 2626 3069 3301 3317 3493 3542 3586 3622 3779 3938 3940 3996 4182 4221 4256
at_slots service-literals literals 1310 1398 2166 2628 2921 2935 3075 3926
at_slots service-enums enum-layers 278 1912 2677 3382
at_slots service-trigger service-discovery 48 119 158 278 343 370 423 538 554 652 695 888 1112 1123 1128 1245 1279 1310 1398 1501 1563 1601 1836 1912 2094 2166 2205 2517 2626 2628 2677 2921 2935 3069 3075 3301 3317 3382 3465 3493 3542 3586 3622 3779 3926 3938 3940 3996 4007 4182 4221 4256 4293
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-tt-service service-discovery
```

For `7ea2dacc` on Linux x64 and Temurin 17.0.21.1+2, use the same functions.

```bash
select_plan e2f8763ad44f0d0754a604be7866712861f3a8af3ba7e52871da1c87521733ba
at_slots service-original class-queries 48 119 370 423 652 695 888 1112 1123 1128 1245 1279 1501 1563 1601 1836 2205 2517 2626 3069 3301 3317 3493 3542 3586 3622 3779 3938 3940 3996 4182 4221 4256
at_slots service-modifiers literals 48 652 888 1112 1245 1279 1310 1398 1467 1501 1836 2166 2628 2921 2935 3069 3075 3301 3317 3542 3586 3926 3938 3940 4221 4256
at_slots service-parents enum-layers 278 1912 2677 3382
at_slots service-effects service-discovery 48 119 158 278 343 370 423 538 554 652 695 888 1112 1123 1128 1245 1279 1310 1398 1501 1563 1601 1836 1912 2094 2166 2205 2517 2626 2628 2677 2921 2935 3069 3075 3301 3317 3382 3465 3493 3542 3586 3622 3779 3926 3938 3940 3996 4007 4182 4221 4256 4293
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-tt-service service-discovery
```

On `9a8fa8d4` run

```bash
select_plan 32d7228fb3e2ae8a5f359653556d3b863677473a43c9437f251c3d19868b724d
at_slots order-ledger ledger-totals 1415 1615 1786 1936 2097 2221 3033 3925 4180
at_slots order-mail mail-annotations 265 909 1763 2575 3027
at_slots order-sink static-receiver 1415 1615 1786 1936 2033 2097 2221 3033 3667 3925 4180 4247
at_slots order-scheme actions 2033 3667 4247
at_slots order-decisions static-orders 14 31 52 170 212 265 318 453 456 660 666 902 909 1010 1073 1075 1251 1310 1336 1362 1415 1447 1470 1473 1603 1615 1633 1763 1786 1859 1860 1936 1937 1993 2033 2043 2075 2097 2219 2221 2238 2304 2356 2388 2413 2497 2512 2575 2602 2682 2723 2777 2876 2902 2920 2937 3027 3033 3095 3111 3117 3193 3200 3240 3251 3277 3329 3366 3417 3429 3605 3637 3667 3676 3702 3754 3796 3866 3925 4017 4068 4127 4136 4167 4180 4210 4247
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-uu-orders static-orders
at_slots parent-stamp service-discovery 115 274 367 420 553 650 884 1117 1122 1271 1558 1595 1831 2156 2199 2514 2622 3299 3376 3620 3787 3943 4013 4190 4229
at_slots parent-remap kotlin-relays 1114 1595 2199 2622 4123
at_slots parent-classes class-queries 1595 2199 2622 3620 4229
at_slots parent-release release-parents 115 274 367 420 553 650 884 1114 1117 1122 1271 1558 1595 1831 2156 2199 2514 2622 3299 3376 3620 3787 3943 4013 4123 4190 4229
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-uu-parents release-parents
```

On `51dd8b77` run

```bash
select_plan c0085e7d3f7b08bc934bca199ac5bc70d6afeac005aa160f561af4b545ca3206
at_slots hidden-service service-discovery 162 384 985 1016 1228 1505 1602 1881 1917 2028 2497 2516 3066 3361 3633 3685 3821 3922 3962 3993 4033 4237
at_slots hidden-creators creator-rows 162 864 985 1016 1505 1602 1881 2368 3361 3821 3922 3993 4033 4237
at_slots hidden-providers store-providers 162 384 864 985 1016 1228 1505 1602 1881 1917 2028 2368 2497 2516 3066 3361 3580 3633 3685 3821 3922 3962 3993 4033 4217 4237 4261
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-vv-hidden store-providers
```

On `f8f88e33` run

```bash
select_plan 5cd9d9ea92498b8135ba7187938459bb2c533b4942686de72eeb4dc341145810
at_slots product-owned owned 788 915 1277 1530 2348 2665 2844 2954 3937
at_slots product-shadow product 788 915 1277 1530 2348 2665 2844 2954 3937
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-ww-product product
at_slots header-service service-discovery 2709
at_slots header-depot header-history 2709
at_slots pickup-compat compatibility 66 394 398 458 522 595 1004 1015 1020 1062 1111 1233 1419 1532 1606 1803 1827 1922 2104 2204 2208 2228 2229 2309 2355 2368 2391 2662 2664 2880 3032 3072 3089 3117 3309 3468 3492 3597 3605 3713 3719 3757 3792 3902 3915 3965 3970 4107 4251
at_slots pickup-formats message-formats 66 394 595 1004 1233 1419 1606 1827 2204 2229 2355 3032 3089 3309 3792 3902
at_slots pickup-reads pickup 66 394 398 458 522 595 990 1004 1015 1020 1062 1064 1111 1233 1419 1532 1606 1803 1827 1922 2045 2104 2204 2208 2228 2229 2309 2355 2368 2391 2662 2880 3032 3072 3089 3117 3309 3468 3492 3595 3597 3605 3691 3713 3719 3757 3792 3902 3915 3965 3970 4107 4251
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-ww-pickup pickup
at_slots header-retention retention-history 2709
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-ww-header header-history
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-ww-retention retention-history
```

On `ae8420e3` run

```bash
select_plan 45411586be662e7741907191a438596d58bfbb3017b9be61ab6062b1157ea78d
at_slots stock-binary portable-binary 269 393 1673 1972 2559 3556 3561 3875 4064 4210 4226
at_slots stock-query portable 269 393 1673 1972 2559 3556 3561 3875 4064 4210 4226
at_slots stock-entry portable-factories 1972 3556 4064 4210 4226
at_slots stock-filters portable-filter 269 393 1673 1972 2559 3556 3561 3875 4064 4210 4226
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-xx-portable-filter portable-filter
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-xx-portable-binary portable-binary
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-xx-portable-tags portable-tags
```

On `b5862c48` run

```bash
select_plan 661dbf05b30e23003ea50559c25850f490555dd85d2077bed8687d5257e3bb9c
at_slots broker-prev product 788 915 1277 1530 2348 2665 2844 2954 3937
at_slots parcel-prev migration 788 915 1277 1530 1728 2348 2665 2844 2954 3472 3937 4223
at_slots views-read dispatch-views 788 915 1277 1530 1728 2348 2665 2844 2954 3472 3937 4223
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-yy-views dispatch-views
at_slots basket-keys keys 213 489 644 1818 2144 2436 4032 4340
at_slots basket-remaining keys 450 558
at_slots basket-old accessors 213
at_slots basket-label handles 213
at_slots basket-grants access-grants 213
at_slots basket-companion access-grants 450
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-yy-access access-grants
at_slots grants-rows access-grants 180 280 317 471 757 827 832 1142 1511 1785 1944 2326 2596 3203 3262 3373 3810 3845 3991 4003 4004 4162 4228
```

On `c9e79149` run

```bash
select_plan bb28f06cf11300513ed49f11ef81ad15753726a663d8ba138505a5f875a6939a
at_slots adder-prev portable-binary 135 521 561 1729 1790 2210 2927 3659 4317
at_slots adder-read portable-parents 135 521 561 1729 1790 2210 2927 3659 4317
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-zz-parents portable-parents
at_slots transit-older17 annotation-keys 85 202 452 1136 1549 1780 1821 2079 2346 2696 3120 3168 3475 3799 3947 4216
at_slots transit-route17 transit-labels 85 106 202 452 569 761 1136 1549 1780 1821 2079 2346 2696 3120 3168 3323 3475 3799 3947 4157 4216
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-zz-route transit-labels
at_slots archive-prev generic 62 291 312 315 551 771 831 844 951 1508 1515 2135 2379 2456 2886 2921 2975 3246 3476 3573 3762 3971 3988 3994 4087 4307
at_slots archive-bounds array-bounds 62 291 312 315 348 366 551 771 831 844 951 1197 1508 1515 1557 2135 2379 2435 2456 2886 2897 2921 2975 3246 3348 3476 3573 3762 3971 3988 3994 4087 4307
at_slots archive-helper-old generic 23
at_slots archive-helper array-bounds 23
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-zz-archive array-bounds
at_slots mixer-methods method-owners 406 507 749 923 1355 1525 1773 1968 2269 3101 3673 4047 4076
at_slots mixer-flags intersections 406 749 1213 1355 1364 1773 1968 3673 3812 4047
at_slots mixer-fields accessors 406 749 1213 1355 1364 1773 1968 3673 3812 4047
at_slots mixer-parameters method-parameters 406 749 1213 1355 1364 1773 1968 3673 3812 4047
at_slots mixer-origin origin-queries 3812
at_slots mixer-reads mixer 406 507 749 923 1355 1525 1773 1968 2269 3101 3673 4047 4076
at_slots mixer-active mixer 1213 1364 3812
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-zz-mixer mixer
```

On `c9e79149` with BellSoft 21.0.13.1+5, rebuild the inventory and use separate result directories for these annotation pilots.

```bash
select_plan e568985fb91d0b2afb98a1870f1f07edcc84b2e0971c80d63686ead176a4ac3e
at_slots transit-older21 annotation-keys 85 202 452 1136 1549 1780 1821 2079 2346 2696 3120 3168 3475 3799 3947 4216
at_slots transit-array21 array-roles 85 106 202 452 569 761 1136 1549 1780 1821 2346 2696 3120 3168 3323 3475 3799 3947 4157 4216
at_slots transit-route21 transit-labels 85 106 202 452 569 761 1136 1549 1780 1821 2079 2346 2696 3120 3168 3323 3475 3799 3947 4157 4216
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-za-route transit-labels
```

On `67c60180` run

```bash
select_plan cfa0970331189d048d62f0ba4f77a756587cc4b252b3056604f728a85eeade94
at_slots archive-regression array-bounds 314 346 362 852 1201 1551 2377 2435 2454 2919 3374 4344
at_slots archive-baseline generic 314 852 2377 2454 4344
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-zb-archive array-bounds
at_slots shelf-older mail-annotations 143 340 628 658 707 730 798 819 940 970 1220 1326 1877 1952 2207 2366 2536 2794 3256 3304 3398 3551 3693 3718 3998 4194 4334 4339
at_slots shelf-labels binary-labels 143 255 340 707 1047 2207 3718 4374
at_slots shelf-service service-discovery 561 628 704 798 940 1295 1695 1813 2143 2756 2816 3304 4339
at_slots shelf-query class-queries 561 628 704 798 940 1295 1695 2143 2756 2816 3304 4339
at_slots goods-items shelf 143 255 340 707 730 798 1047 2207 2366 3718 4339 4374
at_slots goods-rest shelf 628 658 704 819 940 970 1220 1326 1695 1877 1952 2536 2794 2816 3256 3304 3398 3551 3693 3998 4194 4334
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-zb-goods shelf
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-zb-transit-labels transit-labels
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-zb-dispatch-views dispatch-views
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-zb-access-grants access-grants
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-zb-portable-parents portable-parents
at_slots choice-views portable-views 155 366 672 962 1008 1961 2048 2166 2204 3218 3487 3586 3627 3872 3992 4096 4243 4363
at_slots choice-factory portable-factories 155 366 672 962 1008 1961 2048 2166 2204 3218 3487 3627 3872 3992 4096 4243 4363
at_slots choice-dynamic portable-choice 155 366 672 962 1008 1961 2048 2166 2204 3218 3487 3586 3627 3872 3992 4096 4243 4363
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-zb-choice portable-choice
at_slots parcel-tags delivery-labels 154 530 546 593 613 667 985 1634 1794 2023 2066 2398 2623 2901 2958 4115 4248
at_slots delivery-columns annotation-keys 154 530 546 593 613 667 985 1634 1794 2023 2066 2398 2623 2901 2958 4115 4248
at_slots delivery-flags array-roles 154 530 546 593 613 1794 2023 2398 2623 2901 2958 4115 4248
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-zb-parcel delivery-labels
at_slots consign-parents release-parents 143 340 695 707 798 802 803 871 940 1311 1330 1761 1976 2207 2286 3232 3304 3419 3504 3591 3718 3977 4032 4265 4339
at_slots consign-service service-discovery 695 802 803 1311 1330 1761 1976 2286 3232 3419 3504 3977 4032 4265
at_slots consign-query class-queries 695 803 1311 1330 1761 1976 2286 3419 3504 3977 4032 4265
at_slots consign-shelf shelf 695 803 1311 1330 1761 1976 2286 3419 3504 3977 4032 4265
at_slots consign-lots published-types 143 255 340 695 707 798 802 803 871 940 1047 1311 1330 1761 1976 2207 2286 3232 3304 3419 3504 3591 3718 3977 4032 4265 4339 4374
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-zb-lots published-types
```

On `8648b554` run

```bash
select_plan e65acd81a24515af03a3cc9c7e16975b8393151bdd3839e9d6a177170edf0766
at_slots booking-mail mail-annotations 934 2383 2884 2938 3092 3404 3510 3608 3737
at_slots tickets-prior generic 934 1021 1141 1261 1312 1828 2376 2383 2667 2776 2884 2938 3011 3092 3404 3510 3600 3608 3737
at_slots tickets-order admissions 865 934 1021 1141 1261 1312 1828 2341 2376 2383 2667 2776 2884 2938 3011 3092 3404 3510 3600 3608 3737
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-zc-entry admissions
```

On `1271226d` run

```bash
select_plan c67d9faca2afa35cc2630e28cc8682916dacaef50a90d091de54c2b8affa2ac6
at_slots tickets-prior-new generic 432 505 547 627 673 992 1239 1689 2254 2386 2527 2571 2711 2943 2979 3027 3221 3403 3406 3515 3739 3934
at_slots tickets-shelf shelf 432 505 547 627 673 992 1239 1689 2254 2386 2527 2571 2711 2943 2979 3027 3403 3515 3739 3934
at_slots tickets-repeat admissions 505 541 547 673 866 992 1239 1689 2254 2349 2386 2527 2571 2711 2943 2979 3221 3403 3406 3515 3739 3934
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-zd-entry admissions
```

For `fccd5223` and later, overlay only the current harness after building each revision. Omit the `00f06be4` overlay so the grader matches the dual-threshold launcher.

On `fccd5223` run

```bash
select_plan eb896404839abb0c4b0ef3700f5b51992c3236aabdf743fa26caee1ec7dc15e8
at_slots ze-founders-old abstract 124 211 413 821 860 2521 2835
at_slots ze-founders-new creator-rows 124 211 821 860 1902 2521 2835
at_slots ze-rejected-old creation 310 1228 1341 1549 1785 2342 3020 3428 3587
at_slots ze-rejected-new rejections 310 1228 1341 1549 1785 2342 3020 3428 3587
at_slots ze-resolution-old compound 69 345 1741 2283 3659
at_slots ze-resolution-new origin-queries 69 345 1265 1741 2283 3659 4386
at_slots ze-packet-old dispatch 521 1875
at_slots ze-packet-new packet-edges 521 1875
at_slots ze-companions-old compatibility 211 1902 2835
at_slots ze-handles-old hidden 310 1228 1341 1785 2342 3020
```

On `06e338ce` run

```bash
select_plan e407b975eab2bab75c445ef5f012a5285d1915fea30889902dbb946366caa326
at_slots tickets-check admissions 294 731 1085 2594 2954 3325 3516 3570 3776 4032 4163
at_slots visibility-library release-parents 958 1261 3141 3353 4117
at_slots visibility-shelf shelf 958 1261 1867 2886 3141 3353 4117
at_slots visibility-lots published-types 958 1261 1867 2785 2886 3141 3353 4117
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-zf-entry admissions
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-zf-lots published-types
```

On `914d1d20` run

```bash
select_plan ded44c2094e2bb516a2ff85164355b77b6ce81941c9997cdaafcc8c56a6ce59c
at_slots tickets-overloads admissions 439 645 1082 1102 1340 1506 2027 2179 2849 3347 3649
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-zg-entry admissions
at_slots tickets-other admissions 69 902 1730 1896 2455 2666 2800 3063 3105 3313 3432
at_slots manifest-contract member-contract 69 520 997 2069 2445 2866 3284 3988
at_slots manifest-nested manifests 69 439 520 902 997 1082 1340 1506 1896 2027 2069 2445 2455 2666 2800 2849 2866 3063 3105 3284 3313 3347 3432 3649 3988
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-zg-missing manifests
at_slots orders-pickup pickup 92 152 304 368 576 628 678 1026 1077 1461 1573 1700 1763 2234 2569 2730 2806 3078 3405 3520 3603 3613 3785 3816 3855 4008 4041 4069 4366 4520
at_slots orders-shelf shelf 549 1098 1104 1454 2387 3314 3461 3580
at_slots orders-lots published-types 549 1098 1104 1454 1703 2387 3314 3461 3580
at_slots orders-freight freight 92 152 304 368 549 576 628 634 678 837 845 1026 1077 1098 1104 1454 1461 1621 1700 1703 1763 1966 2219 2234 2387 2569 2755 2806 3078 3314 3405 3461 3520 3580 3603 3832 3855 4008 4041 4054 4069 4130 4366 4463 4520
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-zg-lots published-types
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-zg-freight freight
```

On `d5010b88` run

```bash
select_plan c64f92f7e4f2d43587a13d0b93804e707f8b500bff0fb79dabd6e5af1b163084
at_slots tokens-bounds admissions 125 338 592 679 716 763 1057 1365 1531 1801 2243 2365 2413 2464 2568 2739 2811 2894 2992 2998 3442 3469 3981 4220 4381
at_slots tokens-missing manifests 192 296 338 466 592 679 716 763 1057 1365 1531 1801 1941 2243 2365 2413 2452 2464 2739 2811 2992 2998 3442 3469 3734 4220 4314 4381
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-zh-missing manifests
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-zh-entry admissions
```

On `ef396648` run

```bash
select_plan c938085ab557f7f3ba84dd44bbf9788a3b1db26426deab8d456f82eea1e02e2f
at_slots recheck-scope scope 1261 1438
at_slots recheck-classes classes 1438
at_slots recheck-generic generic 1158
at_slots recheck-unindexed-members unindexed-members 1361 2167
at_slots recheck-jvm-factories jvm-factories 1320 2692
at_slots recheck-creation-full creation-full 1320 2692
at_slots recheck-exact-lookup exact-lookup 2167 4157
at_slots recheck-slots slots 1041 1374 2079
at_slots recheck-hierarchy hierarchy 1546
at_slots recheck-access-grants access-grants 3554
at_slots recheck-numeric-slots numeric-slots 3534
at_slots recheck-flags member-contract 1041 4071
at_slots recheck-settings settings 1261 1438 3554
at_slots recheck-generic-key generic-key 1158
at_slots recheck-member-contract member-contract 1041 1374 2079 4071
at_slots recheck-route-registry route-registry 1041 2079
at_slots recheck-archived-annotations archived-annotations 4071
at_slots recheck-bindings bindings 2167
at_slots recheck-restricted restricted 1361
at_slots recheck-handles handles 4157
at_slots recheck-links links 1546 4157
at_slots recheck-platform-types platform-types 3534
at_slots recheck-rejections rejections 1320
at_slots offers-before hierarchy 538 625 974 1119 2571 3112 3291 3429 3535 3643 4003 4063 4161 4212 4242 4531
at_slots offers-platform platform-types 303 427 1504 1699 2321 2664 3003 3375 3746 3995 4210 4425
at_slots flexible-arrays java-arrays 427 1039 1270 1277 1860 1893 2754 3017 3049 3173 3375 3572 3746 3870 3953 4051 4425
at_slots flexible-platform platform-types 1039 1270 1277 1860 1893 2754 3017 3049 3173 3572 3870 3953 4051
at_slots flexible-receivers receiver-types 427 3375 3746 4425
at_slots flexible-parents parent-shapes 427 3746 4425
at_slots flexible-generic generic 1893 3173 3375
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-zk-platform platform-types
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-zk-arrays java-arrays
at_slots hubs-old schema-update 450 569 1911 2067 2158 3123 3592 4178 4446
at_slots hubs-immediate schema-update 168 660 912 1255 1820 2333 2531 3230 3275 3529 4325 4563
at_slots hubs-indexed indexed-layout 168 660 912 1255 1812 1820 2333 2531 2687 3104 3170 3207 3230 3275 4079 4162 4168 4325 4563
```

On `e808b536` run

```bash
select_plan 838be3bfc0b529e8d0603772991f5bf087cc63df2194628c54e308b96b5defa9
at_slots orders-leaf pickup 47 85 150 251 264 453 507 568 640 642 744 787 868 926 946 1139 1164 1247 1331 1496 1505 1626 1813 1888 1962 1996 2147 2155 2227 2232 2279 2327 2337 2365 2370 2553 2625 2689 2955 2983 3010 3172 3217 3271 3289 3301 3317 3437 3457 3603 3678 3696 3706 3756 3888 3925 4103 4260 4276 4309 4344 4536
at_slots orders-repeat freight 251 264 568 640 642 744 787 868 919 926 946 1164 1247 1331 1496 1505 1813 1888 1996 2147 2155 2227 2232 2279 2327 2337 2365 2370 2553 2689 2955 2983 3172 3217 3271 3277 3301 3317 3437 3457 3603 3678 3696 3706 3707 3888 3925 4103 4260 4344 4409 4536
at_slots orders-pickup-check pickup 1462 4068
at_slots orders-shelf-check shelf 919 3707 4409
at_slots orders-lots-check published-types 919 973 3707 4409
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-zj-freight freight
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-zj-pickup pickup
```

On `366385c6` run the matching inputs below. For exact replay of the archived pilot launcher use `integration/compiler_profile_hybrid.py` from `a4a51597` in this disposable checkout. A single input leaves no choice for the planner.

```bash
select_plan c938085ab557f7f3ba84dd44bbf9788a3b1db26426deab8d456f82eea1e02e2f
at_slots offers-select2 supplier-types 538 625 974 1119 2571 3112 3291 3429 3535 3643 4003 4063 4161 4212 4242 4531
at_slots offers-variants supplier-types 303 427 1504 1699 2321 2664 3003 3375 3746 3995 4210 4425
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-zk-offers supplier-types
```

On `434951f1` run

```bash
select_plan c938085ab557f7f3ba84dd44bbf9788a3b1db26426deab8d456f82eea1e02e2f
at_slots hubs-frozen hub-upgrade 450 569 1911 2067 2158 2687 3104 3123 3207 3592 4168 4178 4446
at_slots hubs-nested hub-upgrade 168 660 912 1255 1812 1820 2333 2531 3170 3230 3275 3529 4079 4162 4325 4563
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-zk-hubs hub-upgrade
```

On `bccd7bf0` run

```bash
select_plan 5606e7b87e9bbc852507e0c2a17938398fd13b2172034a20f7320b44d0db6351
at_slots default-pre array-roles 39 87 179 196 288 445 676 750 761 1171 1313 1541 1630 1832 1923 1999 2030 2062 2334 2410 2894 3102 3177 3226 3391 3686 3926 4287 4472 4511 4521
at_slots default-schema schema-update 761 1630 1832 1923 2030 3177 3275 3481 3686 3899 3926 4163 4472 4511 4521 4575
at_slots stamp-marker marker-edges 2398 3177 3391
at_slots marker-final lite 969
```

The `lite` pilot adds the adapter classpath when packing. Its selected IDs match above and its resulting `current-plan.json` must hash to `3310ed16538da7f282a3b6aac01a64b920bc5a9ec7b583bc4c0c05d56b11d0d5`.

On `97f37f20` run

```bash
select_plan 5606e7b87e9bbc852507e0c2a17938398fd13b2172034a20f7320b44d0db6351
at_slots default-hubs hub-upgrade 196 907 1832 1923 2030 2693 3107 3177 3210 3275 3481 3899 3926 4163 4175 4287 4472 4575
at_slots checks-prior annotation-keys 210 235 239 709 1000 1039 1418 1737 1895 2077 2187 2796 2958 3031
at_slots resume-supplier-types supplier-types 622 971 1116 2577 3115 3295 3434 3539 3647 4009 4168 4219 4250 4542
at_slots resume-java-arrays java-arrays 1036 1270 1277 1863 2759 3021 3052 3175 3576 3874 3959 4057
at_slots resume-route-registry route-registry 1038
at_slots resume-generic-key generic-key 1155
at_slots resume-settings settings 1261 3558
at_slots resume-platform-types platform-types 1270 1896 3175 3538 3749
at_slots resume-rejections rejections 1322
at_slots resume-restricted restricted 1363
at_slots resume-member-contract member-contract 1376 2087
at_slots resume-scope scope 1440
at_slots resume-links links 1549
at_slots resume-generic generic 1896
at_slots resume-bindings bindings 2171
at_slots resume-creation-full creation-full 2698
at_slots resume-archived-annotations archived-annotations 4077
at_slots resume-handles handles 4164
at_slots stamp-existing transit-labels 2398 3177 3391
# In the disposable checkout copy these three files from 4f065266 before this last selection.
# integration/compiler_oracles/Parcels.kt and integration/compiler_profile_{inputs,diagnostics}.py
at_slots parcel-walk parcel-order 39 87 179 196 288 445 750 761 1313 1630 1832 1923 2030 2410 3102 3275 3481 3926 4163 4287 4472 4511 4521
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-zm-parcels parcel-order
```

On `2154cf95` run

```bash
select_plan 8eed440ef2ff673f8d91b11744aad4ff74229311a6469504fa3f12265274c81e
at_slots parent-before service-discovery 581 903 913 1317 1515 1580 1608 1613 1728 1905 2415 2505 2979 3198 3257 3316 3379 3455 3535 3708 3855 3917 4022 4123 4404
at_slots parent-stock stock 581 903 913 1317 1515 1580 1613 1728 1905 2415 2505 2979 3198 3257 3304 3316 3379 3455 3535 3708 3855 3917 4022 4123 4404
at_slots descriptor-old binary-arguments 401 482 580 713 1218 1457 1797 1989 2239 2783 3276 3881 4190 4362
at_slots descriptor-array archived-annotations 401 482 580 713 1218 1457 1797 1989 2239 2783 3276 3881 4190 4362
at_slots descriptor-unit archived-annotations 3743
at_slots wire-only transfers 713 2239 3743
at_slots board-unit flag-board 713 2239 3743
at_slots parcel-parent parcel-order 191 752 1644 3492 3944 4541
at_slots stamp-parent transit-labels 2411
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-zn-stock stock
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-zn-wire transfers
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-zn-board flag-board
```

On `2d260efd` run

```bash
select_plan 2efc6777a98caea7f513a2aa0a67b95acae7b9db27586daf11377ccdd3b6a234
at_slots fields-prior mail-annotations 32 250 304 343 432 452 494 519 703 1011 1065 1073 1377 1446 1578 1623 1626 2001 2228 2353 2598 2749 3024 3149 3361 3437 3806 4095 4098 4470
at_slots fields-scanned batch-fields 32 250 304 343 432 452 494 519 703 1011 1065 1073 1096 1377 1446 1578 1623 1626 2001 2228 2353 2598 2749 3024 3149 3361 3371 3437 3547 3806 4095 4098 4470
at_slots parcel-ordered parcel-order 162 358 369 420 464 700 872 1095 1338 1390 1640 1716 2301 2404 2432 2438 2444 2459 2540 2638 2777 3115 3142 3146 3220 3280 3556 3724 3737 3943 3998 4022 4073 4075 4143 4272 4278 4282 4503 4559
at_slots invoice-old hub-upgrade 63 415 471 544 581 682 864 1031 1081 1418 1809 2029 2031 2136 2308 2313 2694 2752 3100 3188 3239 3303 3436 3448 3481 3562 3777 3887 3941 4066 4269 4388 4410 4492 4507 4514
at_slots refresh-service-discovery service-discovery 1643 3484 3569
at_slots refresh-stock stock 590 1546 1613 1648 1768 1945 2223 2550 3014 3230 3333 3406 3484 3739 3957 4326 4431
at_slots refresh-archived-annotations archived-annotations 399 487 589 1244 1486 1834 2034 2825 3307 3921 4222 4390
at_slots refresh-binary-arguments binary-arguments 487 589 1244 1834 3307 4222 4390
at_slots refresh-transfers transfers 722 2274
at_slots refresh-flag-board flag-board 3779
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-zo-batch batch-fields
at_slots provider-before batch-fields 301 530 760 807 834 890 1014 1038 1270 1880 1947 2211 2524 2900 3422 3445 3869 3911 4151 4224 4254 4313 4425
at_slots schedule-hubs hub-upgrade 162 308 358 369 420 464 1095 1338 1640 1716 2301 2404 2438 2459 2540 2638 3115 3128 3146 3220 3280 3724 3943 3998 4073 4143 4503 4559
at_slots schedule-schema schema-update 162 308 358 369 420 464 1095 1338 1640 1716 2301 2404 2438 2459 2540 2638 3115 3128 3146 3220 3280 3724 3943 3998 4073 4143 4503
# In the disposable checkout bring in the seven new fixtures from 10f48d48 plus
# integration/compiler_profile_{inputs,diagnostics}.py. Keep the 2d260efd compiler and runtime.
at_slots billing-add invoice-defaults 63 415 471 581 682 864 982 1081 1418 2029 2031 2136 2308 2313 2694 2752 3195 3303 3436 3481 3562 3777 3941 4269 4492 4507 4514
at_slots offer-ordered offer-page 162 358 369 420 464 700 837 872 1095 1338 1390 1640 1668 1716 2301 2380 2432 2438 2444 2459 2540 2638 2777 2842 3115 3142 3146 3220 3280 3556 3724 3737 3943 3998 4022 4073 4075 4143 4196 4272 4278 4282 4503 4559 4618
at_slots provider-print print-registry 301 460 530 760 807 834 890 1014 1038 1270 1766 1880 1947 2211 2524 2900 3422 3445 3539 3869 3911 4151 4224 4254 4313 4425
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-zo-billing invoice-defaults
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-zo-offer offer-page
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-zo-prints print-registry
at_slots provider-slots slots 301 460 807 890 1038 1270 1766 1947 3445 3539 3869 4313
at_slots provider-members member-contract 301 460 530 807 890 1038 1270 1766 1947 3445 3539 3869 4224 4313
at_slots provider-defaults defaults 301 530 807 1038 1270 1947 3445 3869 4224
at_slots provider-generic generic-registry 301 460 807 890 1038 1270 1766 1947 3445 3539 3869 4313
at_slots provider-local local-rows 301 530 807 890 1038 1270 1947 3445 3869 4313
at_slots provider-partitions partitions 1294 1880 1895 2730 3209 3911 4254
at_slots provider-scope scope 1294 1880 3911 4254
at_slots provider-settings settings 1294 1880 3911 4254
at_slots repeat-member50 member-contract 495 707 2003 2471 3961 4659
at_slots repeat-generic50 generic-registry 147 477 681 726 1022 3002 3291 4103 4484 4540
at_slots recheck-slots50 slots 78 970 1179 1327 1489 1792 1927 2395 2506 2819 3246 3334 3663 3706 3708 3807 4238 4321 4620
at_slots format-resolve batch-fields 316 376 543 587 847 990 1154 1240 1311 1439 1601 1631 1681 1759 1965 2422 2740 2774 2959 2982 3087 3178 3240 3255 3327 3426 3601 3699 4297 4397 4525
at_slots schedule-policy live-policy 162 308 369 420 464 872 998 1640 1716 1900 2438 2459 2540 2638 3115 3128 3142 3280 3556 3724 3737 3943 3998 4073 4143 4196 4278 4559
at_slots repeat-invoice-order invoice-defaults 998 1900
at_slots repeat-statics50 array-roles 362 462 530 598 705 807 890 964 973 998 1107 1241 1251 1491 1559 1583 1676 1725 1800 1900 1972 2074 2083 2151 2482 3147 3445 4224 4313 4591 4626
at_slots board-before extension-annotations 93 661 1634 2504 2692 2710 2897 2950 3358 3573 4089 4402
at_slots board-after flag-board 93 661 1634 2504 2692 2710 2897 2950 3358 3573 4089 4402
at_slots rescue-defaults defaults 998 1491 1900 2074
at_slots rescue-members member-contract 998 1491 1900
at_slots orders-flags array-roles 118 3142 3526 3556 3762
# Start a clean 2d260efd fixture tree. Apply only the Shipping, InitialPolicy, CurrentPolicy,
# input and diagnostic changes from 3c481976. Keep the compiler, runtime and routes pinned.
# For the one-owner control, remove lines 9, 11 and 12 from Shipping.kt, change
# Delivery::deliver to Shipping::deliver and subtract 3 from each MARKET_READER line.
at_slots shipping-local market-local 118 998 1491 1900 2074 3142 3526 3556 3762
at_slots shipping-refresh market-refresh 118 998 1491 1900 2074 3142 3526 3556 3762
# Restore those three edits for the separate owners.
at_slots separate-local market-local 118 998 1491 1900 2074 3142 3526 3556 3762
at_slots separate-refresh market-refresh 118 998 1491 1900 2074 3142 3526 3556 3762
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-zo-source-market market-local
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-zo-binary-market market-refresh
```

On `10f48d48` run

```bash
select_plan 2a1e6f76628801a13490d99489db8b3060f398756affe156b9d009feadb9a906
at_slots spring-bill invoice-defaults 63 682 2029
at_slots spring-offer offer-page 1640 2438 2638 3115 3280 3998 4073 4143 4196
at_slots spring-print print-registry 834 1014 2524 2900 3422 3911 4254 4425
at_slots spring-fields batch-fields 32 250 343 494 1096 1446 2228 2749 3024 3361 3547 4095 4470
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-zp-bill invoice-defaults
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-zp-offer offer-page
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-zp-prints print-registry
at_slots spring-decoder generic-registry 460 1038 1270 3539
```

On `8ce3d55d` run

```bash
select_plan cdefb3a09a277b36d84aba13dc31822dec5b9c2b6cee66e97483bac961311e4d
at_slots new-local local-rows 303 519 797 876 1033 1268 1967 3458 3895 4336
at_slots new-settings settings 1292 1897 3937 4281
at_slots new-print print-registry 747 822 1011 1118 1897 2233 2707 2919 3937 4180 4281 4459
at_slots new-generic generic-registry 62 103 135 303 304 453 797 876 887 1010 1023 1033 1142 1156 1214 1268 1362 1450 1464 1520 1647 1656 1781 1854 1900 1967 2060 2183 2351 3083 3221 3458 3492 3556 3736 3758 3891 3895 3900 4062 4329 4336 4413 4429 4474 4517 4558 4629
at_slots orders-together print-registry 903 1259 1482 1855 2334 2411 3117
at_slots jvm-factories-before jvm-factories 482 1223 1358 2762
at_slots jvm-factories-existing jvm-factories 126 576 1332 1780 2169 2306 2371 3037 3218 3283 3353 3580 3789 3940 4077 4084 4519
# For the discarded split, move PrintDefinitions.kt lines 3–9 to PrintTypes.kt in package boundary.
# Make the Sheet default call private fun defaultCopies() = 2 there. Add PrintTypes.kt to
# ADDITIONAL_SOURCES["print-registry"] and retain the original reader.
at_slots orders-separate print-registry 747 822 903 1011 1118 1259 1308 1482 1665 1855 1897 2233 2334 2411 2707 2919 3117 3937 4180 4281 4459
# Start again at 8ce3d55d and apply the JavaFactories, input and diagnostic changes from af6e217f.
at_slots jvm-factories-after jvm-factories 126 482 576 1223 1332 1358 1780 2169 2306 2371 2762 3037 3218 3283 3353 3580 3789 3940 4077 4084 4519
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-zs-factories jvm-factories
# Start again at 8ce3d55d.
at_slots token-ordinary generic 135 304 1156 1362 1450 1464 1520 1854 2060 2183 3083 3891 4062 4558 4629
at_slots token-definite definite 135 304 1854 2060 3083 4629
at_slots token-key generic-key 135 304 1362 1854 2060 3083 3891 4558 4629
at_slots token-suite suite 135 304 1259 1482 1854 2060 2762 3355 3891 4629
```

On `d710e0de` run

```bash
select_plan 105ea016e79da0da1a0127d917b973265b0ef4e1cd4a83ae6ffb2364f3ed9ded
at_slots gauge-prior kotlin-relays 548 672 1305 1586 2600 2630 2754 2855 3028 3602 3861 3975 4154
# Apply only Gauges.kt, its input and diagnostic contract from 8dbe8576.
# For this first run remove blank line 29 of Gauges.kt and subtract 1 from its decision rows.
at_slots terminal-input erased-gauges 548 672 1305 1586 2600 2855 3028 3861 4154 4370
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-zt-terminal erased-gauges
```

On `ee73e17c` run

```bash
select_plan 0c6c8838c4c839278c810bbfd7c3c4166e09af153b61950d15e95943f595b3ab
# Apply only the Shipping, InitialPolicy, CurrentPolicy, input and diagnostic changes from 3c481976.
at_slots order-local51 market-local 123 994 1488 1909 2091 3157 3536 3566 3774
at_slots order-refresh51 market-refresh 123 994 1488 1909 2091 3157 3536 3566 3774
```

On `5bb30838` run

```bash
select_plan d8ec028620ace0977323b40916c306eab613a69e971c5c5d0efbd52b79f342f1
at_slots terminal-prev kotlin-relays 53 583 676 1618 2918 2923 4019
# Apply only Gauges.kt, its input and diagnostic contract from 8dbe8576.
at_slots terminal-now erased-gauges 53 260 583 676 1618 2918 2923 4019
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-zv-terminal erased-gauges
# Start again at 5bb30838 with mutationAdapters and the mode checker from 538ed71d.
at_slots token-recent generic-registry 133 309 1154 1356 1439 1453 1509 1844 2055 2178 3075 3882 4055 4557 4631
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-zv-old-facades facades
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-zv-old-lite lite
at_slots lite-earlier facades 51 683 904 1203 1253 1301 1471 1845 2324 2399 3110 3335 3345 3404 4217 4473 4539
# Apply the Facades, input and diagnostic changes from 4d9e179f.
at_slots lite-functions facades 51 683 904 1203 1253 1301 1471 1845 2324 2399 3110 3335 3345 3404 4217 4473 4539
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-zv-facades facades
# Verify the adapter-inclusive current-plan.json digest for both facades pilots.
# 2c807f6a2d34320a72f4b192708a8c9f0177312821376dcc7727024fd882574d
# Start again at 5bb30838.
at_slots jobs-unindexed unindexed-members 8 89 998 2408 3197 3483 3697
at_slots jobs-react unindexed-members 206 397 656 706 1605 1820 2411 2539 3248 3613 3728 4251 4638
at_slots jobs-hierarchy hierarchy 1410 2373 2752 3304 3511 4667
at_slots jobs-packet packet-edges 1103 1410 2752 3260 3304 3683 3933 4151 4537
# Add JobIndex.kt and the input and diagnostic entries from 6d4529f2.
at_slots jobs-full job-index 8 89 206 397 656 706 998 1103 1410 1605 1820 2373 2408 2411 2539 2752 3197 3248 3260 3304 3483 3613 3683 3697 3728 3933 4151 4251 4537 4638
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-zv-fallbackjobs job-index
# Start again at 5bb30838.
at_slots joined-existing method-owners 260 446 583 670 974 1113 1638 2019 2441 2608 2669 2918 3317 3425 3909 4019 4399
# Add Couriers.kt and its input and diagnostic entries from 858a9fe4.
at_slots joined-orders courier-calls 260 583 670 974 1113 2019 2669 2918 3317 3425 3909 4019
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-courier-calls courier-calls
# Start again at 5bb30838 with Depots.kt and its input and diagnostic entries from 1f729f4a.
at_slots depot-precomp depot-routes 289 362 995
# Add Gates.kt and its input and diagnostic entries from 28d5cffc.
at_slots gates-precomp gate-settings 312 429 510 1008 1092 2014 3632
# Add Loads.kt and its input and diagnostic entries from 2b894ba9.
at_slots loads-precomp stock-levels 2426 2506
# Start again at 5bb30838.
at_slots recheck-unindexed51 unindexed-members 151 197 265 616 622 1119 1246 1353 1470 2116 2494 2508 2567 2712 3090 3134 3204 3324 3648 3659 3749 3754 3811 4341 4454 4487 4491 4521 4568 4645 4691
at_slots recheck-orders51 kotlin-relays 67 394 842 1809 1880 2516 2553 2682 2734 3604 4001
at_slots recheck-hierarchy51 hierarchy 160 185 722 989 1020 1083 1658 1805 2120 2233 2457 2844 3024 3150 3234 3260 3455 3520 3565 3822 4005 4007 4021
# Add RelayKeys.kt, its profile, shared library settings and diagnostics from 762fd4b3.
at_slots fixed-precomp text-relays 2682
```

On `b3864986` run

```bash
select_plan 9c62d120aa1693f6337c2185e772c19a0016a29976f0cde666a361092d5809f9
at_slots revisit-gauge erased-gauges 272 588 4052
at_slots revisit-token generic-registry 137 319 1354 1841 2058 3087 3904 4591 4664
# Add JobIndex.kt and the input and diagnostic entries from 6d4529f2.
at_slots revisit-job job-index 216 403 659 708 1098 1603 1817 2372 2407 2410 2539 3260 3315 3501 3708 3722 3757 4178 4280 4569 4671
# Start again at b3864986.
at_slots revisit-slot erased-gauges 55 680 1614 1821 1957 2931 3230 3338
# Add Couriers.kt and its input and diagnostic entries from 858a9fe4.
at_slots revisit-couriers courier-calls 975 2025 2671 3329 3437 3934
# Start again at b3864986.
at_slots depot-existing binary-arguments 110 124 299 351 368 471 996 1788 1917 2426 2451 2492 2508 2530 2814 2824 3091 3193 3763 3770 3878 4213 4620 4721
# Add Depots.kt and its input and diagnostic entries from 1f729f4a.
at_slots depot-checks depot-routes 124 299 351 368 471 996 1917 2426 2451 2492 2508 2530 2814 2824 3091 3193 3763 3770 3878 4213 4721
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-zw-depots depot-routes
# Start again at b3864986 with Loads.kt and the input and diagnostic entries from 2b894ba9.
at_slots loads-handles stock-levels 299 351 368 996 2426 2451 2508 2824 3763 3770 3878
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-zw-loads stock-levels
# Start again at b3864986.
at_slots store-reified reified 3048
at_slots store-fields batch-fields 163 178 187 268 493 1255 1474 1753 1855 1908 1934 2425 2524 3020 3048 3251 3261 3262 3291 3391 3452 3597 3789 3940 4311 4324 4420 4424 4697
at_slots store-annotated batch-fields 139 224 918 2873 3445 3496 3546
at_slots store-literal reified 1934 3251 3789
at_slots store-mail mail-annotations 139 178 187 224 268 493 918 1255 1474 1753 1855 1908 1934 2425 2524 2873 3020 3048 3251 3261 3262 3291 3391 3445 3496 3546 3597 3789 3940 4311 4324 4420 4424 4697
# Add Gates.kt and the input and diagnostic entries from 28d5cffc.
at_slots gates-phases gate-settings 117 187 224 918 1540 1908 1934 2447 2873 3262 3391 3445 3496 4271 4420 4424 4697
at_slots gates-remaining gate-settings 3129
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-zw-gates gate-settings
# Start again at b3864986 with Station.kt and the input and diagnostic entries from f291b97b.
at_slots station-visible station-labels 117 139 163 172 178 187 224 268 414 493 506 898 918 1033 1113 1202 1255 1474 1540 1554 1561 1700 1753 1855 1908 1919 1934 1991 2425 2447 2524 2526 2802 2873 3020 3048 3129 3251 3261 3262 3291 3316 3391 3445 3452 3496 3546 3597 3659 3789 3819 3905 3940 4040 4144 4265 4271 4311 4324 4420 4424 4697 4708
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-zw-station station-labels
# Start again at b3864986.
at_slots emission-old unindexed-members 156 4270 4722
at_slots replay-platform platform-types 41 195 289 530 537 633 696 1378 1467 1478 1551 1618 1693 2035 2363 2376 2549 2558 2616 3033 3062 3249 3368 3517 3667 3891 4293 4313 4337 4462
at_slots revisit-print print-registry 314 884 2057 2139 2187 2469 2544 2677 3531 3578 3657 4366 4582 4615
at_slots repeat-binding kotlin-relays 2685
at_slots repeat-broad kotlin-relays 289 320 792 1378 1755 2376 2387 2553 2616 2740 3249 3668 4024 4117
# Add JobIndex.kt and the input and diagnostic entries from 6d4529f2.
at_slots emission-jobs job-index 156 4722
at_slots revisit-job-more job-index 82 463 833 986 1014 1661 1909 2236 2565 3306 3680 3725 4158 4270 4298 4428
# Start again at b3864986 with RelayKeys.kt, its profile, shared library settings and diagnostics from 762fd4b3.
at_slots repeat-text text-relays 2685
at_slots repeat-fixed text-relays 289 320 792 1378 1755 2376 2387 2553 2616 2740 3249 3668 4024 4117
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-zw-text text-relays
# Start again at b3864986.
at_slots tickets-local keys 94 507 567 743 1056 1190 1357 1945 2044 2546 2600 3583 3682 3732 4101 4202 4240 4246 4283 4340 4471 4564
at_slots tickets-binary catalog-keys 333 507 567 666 743 845 1056 2044 2355 2389 2546 2600 3583 3682 3694 3732 4202 4283 4471 4564 4565
# Add Tickets.kt and its input and diagnostic entries from 871f680f.
at_slots ticket-keys-now ticket-keys 507 567 743 1056 2044 2546 2600 3583 3682 3732 4202 4283 4471 4564
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-zw-fares ticket-keys
# Start again at b3864986. The first five advisory selections each use two profiles and 48 marked K2 passes.
at_slots breadth-batch-fields batch-fields 2306 2761
at_slots breadth-binary-arguments binary-arguments 14 165 288 325 662 883 948 1256 1285 1512 1824 2020 2247 2358 2484 2912 2987 3185 3549 3803 4322 4589
at_slots signals-platform-types platform-types 228 477 595 599 651 694 863 910 1007 1034 1095 1356 1648 2419
at_slots signals-unindexed-members unindexed-members 784 804 810 929 1627 2334 2746 2963 3167 4025
at_slots signals-next-binary-arguments binary-arguments 191 196 274 304 1267 1335 1682 2901
at_slots signals-next-platform-types platform-types 1046 1181 1390 1801 1826 1902 1924 1999 2022 2346 2721 2789 3114 3475 3509 4374
at_slots signals-third-binary-arguments binary-arguments 1298 2934 2954 3085 3250 4521
at_slots signals-third-generic-registry generic-registry 68 890 1009 1021 1138 1634 1643 1887 2340 3221 3500 3754 3916 4355 4444 4458 4503 4546
at_slots signals-four-platform-types platform-types 68 890 1009 1021 1634 1643 1887 1973 2340 2792 3021 3221 3627 3643 3666 3748 3773 4355 4458 4692
at_slots signals-four-unindexed-members unindexed-members 484 3661 3736 3903
# Replay the 11 prior detectors omitted by the c01ffd46 schedule.
at_slots planned-away-annotation-keys annotation-keys 247 251
at_slots planned-away-compatibility compatibility 1726 3415
at_slots planned-away-enums enums 4187
at_slots planned-away-factory-keys factory-keys 3448
at_slots planned-away-marker-edges marker-edges 4179
at_slots planned-away-module module 735
at_slots planned-away-publish-order publish-order 3738 4108
at_slots planned-away-scope scope 1473
# Complete the out-of-schedule selection. Nine platform-types pairs already ran in signals-four.
at_slots extra-platform-types platform-types 1040 3754 4546
at_slots extra-scope scope 5 500 557 641 1036 1882 1988 2529 2542 3958 4306 4680
# Start again at b3864986. Include the two additional leads from the combined histories.
at_slots prior-creator creation-full 2757
at_slots prior-inherited unindexed-members 3448
at_slots elsewhere-compatible compatibility 637 795 906 931 1145 1215 1714 2115 2444 4112 4700
at_slots elsewhere-mail mail-annotations 25 95 903 1525 2176 2348 3049 3631 3893 3907 4319 4404 4535
at_slots elsewhere-marker-edges marker-edges 35 87 96 356 933 1142 2582 2990 3388 3426 4453 4727
at_slots elsewhere-print-registry print-registry 418 462 547 590 774 840 1223 1416 1731 1863 3701 3889
at_slots replay-owned owned 1385 2886 3093 4262
at_slots replay-product product 1385 2886 3093 4262
at_slots elsewhere-batch-fields batch-fields 76 114 367 578 862 979 1228 2047 2150 2457 3015 3576 3595
at_slots elsewhere-module module 528 790 853 860 1406 2654 2709 3164 3541 3952 4392
at_slots continue-erased-gauges erased-gauges 64 70 648 675 911 951 1001 1035 1905 2513 3551 4414
at_slots continue-mail-annotations mail-annotations 379 697 1363 1479 2433 2738 3128 3168 3172 3213 3503 3779
# Start with mutationAdapters for both arms. Check the adapter-inclusive current-plan.json
# digest 537346d9a611a3e9460b8e21f60b6796b0eb07d5ad0a610583ce41abed35471b for each Lite pilot.
at_slots replay-shadow lite-shadow 1612 2560
at_slots replay-shadow-extra lite-shadow 427 449 805 2326 2625 2884 3057 3875
# Apply LiteOwners.kt and its profile and diagnostics from 51d589a6.
at_slots lite-owners-final lite-owners 1612 2560
at_slots lite-owners-final-extra lite-owners 427 449 805 2326 2625 2884 3057 3875
# Use the adapter-aware mode checker from 51d589a6.
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-zw-companion lite-owners
# Start again at b3864986 with mutationAdapters and the same adapter-inclusive pin as above.
at_slots prior-facade facades 1473 1842
# Apply Facades.kt and its profile and diagnostics from 4d9e179f.
at_slots repeat-facade facades 1473 1842
# Start again at b3864986 without adapters.
at_slots getters-mail mail-annotations 87 2912 3551
at_slots getters-before member-contract 87 2912 3551 4535
# Add Headers.kt and the column-labels profile, binary dependency and diagnostics from 895b5611.
at_slots getters-external column-labels 87 2912 3551 4535
# Start again at b3864986.
at_slots repeat-related-priority related-indexed 286 465 2757
at_slots repeat-creator-priority creation-full 491
at_slots repeat-jvm-priority jvm-factories 491 2757
at_slots repeat-origin-priority origin-queries 607 865 2067 2757 2887 2930 3580 4548
at_slots signals-archived archived-annotations 14 191 304 2901 2954 3085 3250
at_slots signals-transfers transfers 14 191 304 2901 2954 3085 3250
at_slots continue-member-contract member-contract 73 169 335 478 541 1183 1352 1369 2416 2574 3824 4248 4556
at_slots continue-origin-queries origin-queries 19 255 881 1073 1288 1500 1705 1772 2944 3327 3484
at_slots optional-present published-types 104 791 895 950 1046 1059 1151 1181 1390 1441 1455 1669 1826 1902 2068 2240 2315 2418 2556 3021 3497 3539 3594 3652 3666 3728 3802 3971 4022 4059 4188 4301 4395 4577
at_slots mapped-projections projection-views 228 477 595 651 694 1034 1197 1265 1924 1949 1999 2789 2792 2804 2985 3513 3627 3643 3748 3773 4266 4344 4626 4692 4726
at_slots repeat-factory-stability factory-keys 2104 4596
at_slots live-earlier-arguments binary-arguments 2392
at_slots live-earlier-commands commands 4596
at_slots live-previous-rows derivations 218 374 693 896 1057 1278 2104 2392 2620 4409 4677 4718
at_slots repeat-live-parents replacement 218 374 693 896 1057 1278 2104 2392 2620 4409 4677 4718
# Start again at b3864986. Add the array-roles input and observations from 087d89e4.
at_slots reference-zw array-roles 1549 2103 2577
# Start again at b3864986.
at_slots class-query-zw class-queries 813 986 1645 1795 2201 3870
# Add projected-keys and its contract from 60c64e25 to b3864986.
at_slots projected-zw projected-keys 986 1645
at_slots projected-reports projected-keys 825
# Add histogram-keys and its contract from f9a573e8 to b3864986.
at_slots histogram-zw histogram-keys 2155 3097 3499 4151
# Start again at b3864986.
at_slots class-flags-service service-discovery 140 1210 1699 2438 2766 2880 3838 4197 4609
at_slots class-flags-abi published-types 140 1210 1699 2438 2766 2880 3838 4197 4609
at_slots class-flags-old class-queries 140 1210 1699 2438 2766 2880 3838 4197 4609
at_slots keep-replacement replacement 1699 2438 2766 2880 3838 4197 4609
at_slots chart-previous payload 328 679 2190 2344 2431 2773 2836 3032 3090 3342 3812 3988 3991 4131 4150 4159
# Add chart-labels from 7aeb5ec9, including its generator, follow-up and report contract.
at_slots chart-parents chart-labels 328 679 2024 2030 2190 2344 2431 2773 2836 3032 3090 3342 3812 3988 3991 4131 4150 4159
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-zw-charts chart-labels
# Start again at b3864986. With mutationAdapters, verify the adapter-inclusive digest above.
at_slots parent-old-base lite 140 226 253 709 1016 1019 1310 1654 1699 1808 2232 2302 2327 2328 2438 2462 2487 2568 2644 2766 2891 3387 3625 3690 3767 3800 3838 3848 4030 4037 4039 4055 4197 4339 4476 4512 4609
at_slots narrow-base lite 480 976 1684 1939 3112 3901 4026
# Add LiteParents.kt and the profile and report entries from 23e5a804. Keep the original preferences.
at_slots parent-split-lite lite-parents 140 356 1019 1210 1654 1699 2232 2327 2438 2462 2766 3838 4037 4039 4055 4197 4609
at_slots narrow-parents lite-parents 480 976 1684 1939 3112 3901 4026
# Apply 5e8712f6 to these entries. Use the adapter-aware mode checker from 51d589a6.
at_slots parents-traits lite-parents 140 356 1019 1210 1654 1699 2232 2327 2438 2462 2766 3838 4037 4039 4055 4197 4609
at_slots narrow-traits lite-parents 480 976 1684 1939 3112 3901 4026
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-zw-lip lite-parents
# Hold the five controls, ten sites and three focused slots constant. No suite in either pilot.
class_flags() (
  local out=build/"$1" i pin
  local -a ids=() cmd=(python3 integration/compiler_profile_shards.py --bundle "$out-control")
  for i in 140 356 1210 1699 2438 2766 2880 3838 4197 4609; do ids+=("${selection[i]}"); done
  pin=$("${cmd[@]}" pack --fresh --jar "$jar" --shards 1 --hybrid 3 \
    --profiles class-queries service-discovery published-types lite-parents replacement --pilot-sites "${ids[@]}")
  "${cmd[@]}" run --id "$pin" --out "$out" --shard 0
  "${cmd[@]}" merge --id "$pin" --out "$out"
)
class_flags flags-three-prior
# Split IndexScope.classModifiers from the hierarchy rule as in 0e341727, retaining all other b3864986 rules.
class_flags flags-three-after
# Start again at b3864986 without adapters.
select_plan 9c62d120aa1693f6337c2185e772c19a0016a29976f0cde666a361092d5809f9
at_slots abstract-was abstract 17 75 384 1086 1843 2647 2896 3896 3949 4215
at_slots menu-previous local-rows 1757 1862 1899 2036 2057 2107 2139 2187 2497 2592 2745 3133 3239 3423 3531 3641 3739 4166 4336 4360
at_slots sig-was-discovery service-discovery 361 946 1218
at_slots sig-was-lookup class-queries 361 946 1218
at_slots signature-shelf shelf 361 582 944 946 1218 1327 1536 1867 1894 1992 2151 2694 2837 3202 3644 4191 4342 4547
at_slots extra18-catalog-keys catalog-keys 10 29 150 242 461 538 921 1359 1517 2341 3609 4008
at_slots extra18-member-contract member-contract 15 202 308 419 608 622 758 859 914 938 1029 1221 1266 1423 1720 1742 2076 2357 2828 3018 3455 3519 4275 4562
at_slots extra18-binary-arguments binary-arguments 710 1332 1387 2924 3622 4190
at_slots extra18-annotation-keys annotation-keys 638 643 811 1010
at_slots extra18-published-types published-types 361 371 677 946 1062 1218 2188 2238 3078
at_slots extra18-origin-queries origin-queries 130 1383 1548 2144 2222 2753 3241 3744 3937 4406
at_slots extra18-kotlin-relays kotlin-relays 2816
at_slots signature-replaced published-types 582 944 1327 1536 1867 1894 1992 2151 2694 2837 3202 3644 4191 4342 4547
# Apply Abstract.kt and its profile and diagnostic contract from 591235b0.
at_slots abstract-reviewed abstract 17 75 384 1086 1843 2647 2896 3896 3949 4215
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-zw-abs19 abstract
# Start again at b3864986. Add the menu-registry files and contracts from eec9c4eb.
# Omit the private Action declaration and both uses for menu-choice.
at_slots menu-choice menu-registry 1757 1862 1899 2036 2057 2107 2139 2187 2497 2592 2745 3133 3239 3423 3531 3641 3739 4166 4336 4360
# Restore all three before menu-linked.
at_slots menu-linked menu-registry 1757 1862 1899 2036 2057 2107 2139 2187 2497 2592 2745 3133 3239 3423 3531 3641 3739 4166 4336 4360
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-zw-links19 menu-registry
at_slots factory-bare menu-registry 314 884 2544 3657 4615
at_slots rows-bare menu-registry 48 279 984 989 1154 1819 2469 2677 3414 3578 4366 4582 4590
# Upgrade Menus.kt, MenuReader.kt and the menu-registry contract to 89ca5699.
at_slots factory-rows menu-registry 314 884 1757 1862 1899 2036 2057 2107 2139 2187 2497 2544 2592 2745 3133 3239 3423 3531 3641 3657 3739 4166 4336 4360 4615
at_slots rows-covered menu-registry 48 279 984 989 1154 1819 2469 2677 3414 3578 4366 4582 4590
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-zw-ctor19 menu-registry
# Start again at b3864986.
at_slots labels-keys annotation-keys 454 559 1447 2676 3363
at_slots labels-unfiltered abstract 31 454 559 1291 1447 2676 3363
at_slots labels-admissions admissions 454 559 1447 2676 3363
at_slots labels-registered print-registry 454 559 1447 2676 3363
at_slots toolbar-previous internal-paths 77 116 160 183 614 688 689 1053 1201 1496 1786 1888 1899 2017 2113 2120 2541 2592 2698 2717 2863 3239 3423 3563 3598 3739 4160 4196 4387 4526 4638 4667 4672
at_slots rows-prior member-contract 48 279 984 989 1154 1819 2469 2677 3414 3578 4366 4582 4590
at_slots rows-visible member-contract 1635 2046
at_slots rows-binary internal-paths 48 279 984 989 1154 1635 1819 2046 2469 2677 3414 3578 4366 4582 4590
# Add the two menu files, diagnostic contract, expected output and library settings from c7d4dad4.
at_slots factory-menus menu-registry 77 116 160 183 314 614 688 689 884 1053 1201 1496 1757 1786 1862 1888 1899 2017 2036 2057 2107 2113 2120 2139 2187 2497 2541 2544 2592 2698 2717 2745 2863 3133 3239 3423 3531 3563 3598 3641 3657 3739 4160 4166 4196 4336 4360 4387 4526 4615 4638 4667 4672
at_slots rows-published menu-registry 48 279 984 989 1154 1635 1819 2046 2469 2677 3414 3578 4366 4582 4590
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-zw-bars19 menu-registry
# Start again at b3864986.
at_slots screen-prior abstract 210
at_slots screen-grants access-grants 31 210 1291
at_slots screen-access accessors 31 210 1291
at_slots screen-bindings bindings 39 86 91 155 409 724 747 954 961 1450 1706 1851 2023 2320 2890 2929 2997 3447 3634 4259 4734
at_slots masks-inventory masks 513 2299 3765 4413
# Apply ScreenLayout.kt, RouteOrder.kt and the route-order settings and diagnostics from 7344e791.
# This early variant fails some JDK and JAR combinations. Only the next variant is suitable for dispatch.
at_slots screen-labels route-order 31 210 1291
at_slots screen-signatures route-order 28 59 151 293 440 780 830 960 1119 1270 1346 1368 1504 1621 1956 2474 3181 3367 3461 3633 3653 3741 4282 4499 4580 4632
# Upgrade both Kotlin files and the route-order contract to cb217e39.
at_slots screen-keys route-order 28 31 59 151 210 293 440 780 830 960 1119 1270 1291 1346 1368 1504 1621 1956 2474 3181 3367 3461 3633 3653 3741 4282 4499 4580 4632
at_slots screen-modifiers route-order 39 86 91 155 213 237 362 409 724 747 954 961 1384 1450 1640 1701 1706 1851 2023 2026 2054 2265 2320 2338 2632 2890 2929 2997 3447 3550 3634 3647 4259 4423 4734
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-zw-routes20 route-order
# Start again at b3864986 with integration/ from c7d4dad4.
at_slots bills-inventory bill-totals 513 866 874 963 2299 2324 3765 4413 4567 4587
# Retain the compiler and replace integration/ with the snapshot from 8a64bc3d.
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/matrix-keys-control20 \
  --runtime-java "$JAVA_HOME/bin/java" --runtime-java "$JDK21/bin/java" --runtime-java "$JDK25/bin/java" route-order
# Start again at b3864986.
at_slots head-access21 access-grants 1656 3561 4703
at_slots head-functions21 compatibility 1145 1215 1714 2444 2949 4700
at_slots modifier-views21 access-grants 209 355 504 695 1759 2952 3200 3566 3747 4534
at_slots mail-report21 mail-annotations 276 662 721 1280 1449 1915 2108 2144 2399 2599 2738 2990 3225 4398
at_slots raw-initial21 raw-types 158 215 234 579 628 799 809 1349 1755 2604 2685 3009 3013 3204 3668 3807 3814 3944 4024 4079 4096 4117 4300 4522 4575 4663
at_slots enum-was21 enum-layers 1052 1948 2176 2433 2650 2893 2913 2914 2957 3004 3257 3556 3865 3892 3982 4585
at_slots java-order21 java-arrays 434 1042 1300 1306 1932 1968 2813 3086 3118 3236 3438 3646 3836 3977 4068 4176 4557
# Retain the compiler and replace integration/ with the snapshot from 8a64bc3d.
at_slots order-fallback22 shelf-views 3699
# Retain the compiler and replace integration/ with the snapshot from 7eca40d6.
at_slots ticket-final22 enum-layers 1052 1948 2176 2433 2650 2893 2913 2914 2957 3004 3257 3556 3865 3892 3982 4585
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-ticket-zw22 \
  --runtime-java "$JAVA_HOME/bin/java" --runtime-java "$JDK21/bin/java" --runtime-java "$JDK25/bin/java" enum-layers
# Start again at b3864986.
at_slots orders-initial22 static-orders 648 775 1104 1345 2599 2828 2835 3450 3455 3540 3605
# Add Gates.kt and the input and diagnostic entries from 28d5cffc.
at_slots gates-unread22 gate-settings 211 648 2599 2828 2835
# Retain the compiler and replace integration/ with the snapshot from b65deeac.
at_slots gates-turn22 gate-settings 117 187 211 648 1347 1908 2599 2828 2835 3262
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-checkin22 \
  --runtime-java "$JAVA_HOME/bin/java" --runtime-java "$JDK21/bin/java" --runtime-java "$JDK25/bin/java" gate-settings
# Start again at b3864986.
at_slots ticket-sales-old22 ticket-sales 859 1829 1978 3876 4466 4641
at_slots ticket-sign-old23 ticket-sales 365 1482 1705 2622 2776 2805 4192 4611
# Retain the compiler and replace integration/ with the snapshot from be5b1865.
at_slots turnstile23 ticket-sales 365 859 948 1482 1515 1671 1705 1829 1892 1978 2083 2622 2776 2805 3592 3599 3791 3872 3876 4192 4260 4276 4466 4611 4641
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-turnstile23 \
  --runtime-java "$JAVA_HOME/bin/java" --runtime-java "$JDK21/bin/java" --runtime-java "$JDK25/bin/java" ticket-sales
# Start again at b3864986.
at_slots java-sign-old23 java-arrays 477 694 1046 1181 1390 1826 1902 1924 3021 3643 3670 3773 4726
# Retain the compiler and replace integration/ with the snapshot from ff6641cc.
at_slots zones-old23 parcel-rates 365 859 948 1482 1515 1671 1829 1892 1978 2083 2622 2776 2805 3592 3791 3872 3876 4260 4276 4414 4466 4611 4641
# Replace integration/ with the snapshot from d8753445.
at_slots kilograms23 parcel-rates 365 859 948 1482 1515 1671 1829 1892 1978 2083 2622 2776 2805 3592 3791 3872 3876 4260 4276 4414 4466 4611 4641
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-kilos23 \
  --runtime-java "$JAVA_HOME/bin/java" --runtime-java "$JDK21/bin/java" --runtime-java "$JDK25/bin/java" parcel-rates
# Replace integration/ with the snapshot from fa3cd0a3.
at_slots calendar23 java-arrays 95 434 477 694 1042 1046 1181 1300 1306 1390 1826 1902 1924 1932 1968 2813 3021 3086 3118 3236 3438 3643 3646 3670 3773 3836 3977 4068 4176 4557 4726
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-clock23 \
  --runtime-java "$JAVA_HOME/bin/java" --runtime-java "$JDK21/bin/java" --runtime-java "$JDK25/bin/java" java-arrays
# Start again at b3864986.
at_slots class-retention23 class-queries 555 630 1411 1560 1577 1683 1937 2273 2695 2697 2947 3233
at_slots layer-old23 nested-defaults 630 1577 1683 2695
# Retain the compiler and replace integration/ with the snapshot from 8a64bc3d.
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-retain23 \
  --runtime-java "$JAVA_HOME/bin/java" --runtime-java "$JDK21/bin/java" --runtime-java "$JDK25/bin/java" class-queries
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-layer23 \
  --runtime-java "$JAVA_HOME/bin/java" --runtime-java "$JDK21/bin/java" --runtime-java "$JDK25/bin/java" nested-defaults
# Replace integration/ with the snapshot from ff6641cc.
at_slots tag-previous23 local-rows 18 528 555 630 745 1137 1411 1415 1560 2107 2139 2187 2273 2607 2695 2782 2947 3651 3699 4145 4179
# Add LocalRows.kt and its input and diagnostic entries from 2e437f52.
at_slots tag-lookup23 local-rows 745 2607 4145
at_slots tag-others23 local-rows 18 179 315 528 555 630 981 1137 1411 1415 1560 2107 2139 2187 2273 2695 2782 2947 3651 3699 4133 4179
at_slots tag-add23 local-rows 851 1727 1916 2045 3474 3863
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-local23 \
  --runtime-java "$JAVA_HOME/bin/java" --runtime-java "$JDK21/bin/java" --runtime-java "$JDK25/bin/java" local-rows
# Start again at b3864986.
at_slots counter-erasure23 erased-gauges 55 62 335 680 1563 1614 1720 1821 1957 2348 2582 2931 3015 3070 3230 3241 3264 3338 3693 3785 3842 4000 4184
at_slots layer-check23 nested-defaults 177 325 376 424 426 466 539 697 710 770 908 1101 1123 1159 2307 2405 2448 2550 2609 2812 3154 3172 3374 3549 3761 3947 3993 4004 4122 4346
# Use integration/ from a6917b4b and Gauges.kt and its profile and diagnostics from 9018a965.
at_slots gauge-batches23 erased-gauges 55 62 70 272 335 588 680 1001 1563 1614 1720 1821 1957 2348 2582 2931 3015 3070 3230 3241 3264 3338 3585 3693 3785 3842 4000 4052 4184
at_slots gauge-others23 erased-gauges 590 881 901 1705 2222 2357 2578 2669 2992 3775 4087
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-gauge23 \
  --runtime-java "$JAVA_HOME/bin/java" --runtime-java "$JDK21/bin/java" --runtime-java "$JDK25/bin/java" erased-gauges
# Return to the parents-traits snapshot above with mutationAdapters.
at_slots prior-price23 lite-parents 62 2528 3258 3785
# Use integration/ from 9018a965 and LiteParents.kt and its profile and diagnostics from d8baccf8.
at_slots prices-final23 lite-parents 62 70 140 335 356 480 976 1019 1210 1654 1684 1720 1939 2232 2438 2528 2766 3258 3785 3838 4026 4039 4055 4061 4609
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-price23 \
  --runtime-java "$JAVA_HOME/bin/java" --runtime-java "$JDK21/bin/java" --runtime-java "$JDK25/bin/java" lite-parents
# Keep b3864986. Use integration/ from deec8cc0.
at_slots withdraw-first23 publish-order 42 798 1129 1196 1774 1941 2305 2569 2832 3058 3604 3711 4049
at_slots withdraw-more23 publish-order 173 2693 3738 4108
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-withdraw23 \
  --runtime-java "$JAVA_HOME/bin/java" --runtime-java "$JDK21/bin/java" --runtime-java "$JDK25/bin/java" publish-order
# Restore integration/ from d8baccf8.
# Add Couriers.kt and its profile and diagnostics from e7efa932.
at_slots parcel-name23 courier-calls 871 951 1131 1386 1548 1580 1647 1658 1721 1942 2153 2682 2879 2968 3024 3276 3385 3806 4074 4555 4593
at_slots supply-extra23old courier-calls 975 2025 2671 3329 3437 3934
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-supply23 \
  --runtime-java "$JAVA_HOME/bin/java" --runtime-java "$JDK21/bin/java" --runtime-java "$JDK25/bin/java" courier-calls
# Start again at b3864986.
at_slots store-headers00 store-providers 81 321 860 1500 2225 2301 2439 2455 2697 2753 2811 3103 3712 3734 4329 4627
at_slots store-late00 store-providers 380 514 645 1179 1765 2038 2645 2906 3515 3574
at_slots store-linked00 store-providers 622 631 754 816 879 914 922 1132 1169 1185 1223 1464 1501 1668 1708 1920 1965 2303 2980 3303 3378 3464 3911 4275 4308 4361
# Use integration/ from 8a64bc3d for the mode checks.
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-store00 \
  --runtime-java "$JAVA_HOME/bin/java" --runtime-java "$JDK21/bin/java" --runtime-java "$JDK25/bin/java" store-providers
# Start again at b3864986.
at_slots external-origins00 internal-paths 127 622 754 858 879 1057 1132 1169 1185 1501 1685 1965 2413 2542 2918 2980 3303 3378 3464 3522 3729 3911 4046 4294 4361
# Use integration/ from 8a64bc3d.
at_slots parent-shapes00 parent-shapes 62 217 320 680 792 858 972 1685 1732 1821 1957 1964 2387 2502 2528 2542 2995 3072 3230 3258 3508 3522 3725 3730 4294
# Restore integration/ from d6af20e3. Add the internal-paths diagnostics from 3b609774.
at_slots paths-zw00 internal-paths 206 293 531 780 970 1002 1058 1278 1315 1401 1520 1532 1637 1646 1685 2089 2223 2621 2645 2660 2684 2690 2940 2969 3060 3285 3484 3547 3739 3828 3894 4069 4173 4218 4303
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-paths-zw00 \
  --runtime-java "$JAVA_HOME/bin/java" --runtime-java "$JDK21/bin/java" --runtime-java "$JDK25/bin/java" internal-paths
# Start again at b3864986.
at_slots external-access00 published-defaults 126 179 315 701 728 751 981 1097 1623 1900 2123 2273 2947 2960 3092 3142 3234 3296 3784 3998 4133
at_slots external-creators00 creator-rows 338 384 531 858 1097 1340 1401 1646 1843 2534 2660 2690 2896 3638 3784 3832 3896 4294
# Use integration/ from 8a64bc3d.
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-published00 \
  --runtime-java "$JAVA_HOME/bin/java" --runtime-java "$JDK21/bin/java" --runtime-java "$JDK25/bin/java" published-defaults
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-builders00 \
  --runtime-java "$JAVA_HOME/bin/java" --runtime-java "$JDK21/bin/java" --runtime-java "$JDK25/bin/java" creator-rows
# Use integration/ from 61147402 with Stock.kt and the stock input and diagnostics from fe5fe38e.
at_slots stock-full00 stock 207 263 267 587 631 800 903 922 1237 1363 1403 1503 1725 2188 2449 2663 3356 3386 3495 3679 4644
at_slots stock-callers00 stock 217 313 411 756 816 972 1332 1464 1550 1732 1850 2502 3007 3686 3725 4167 4308 4427
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-stock00 \
  --runtime-java "$JAVA_HOME/bin/java" --runtime-java "$JDK21/bin/java" --runtime-java "$JDK25/bin/java" stock
# Start again at b3864986 with integration/ from fe5fe38e.
# Add Channels.kt and the channels input and diagnostics from 24cdf6b2. For channel-reads00 only, leave channels out of PARTIAL.
at_slots channel-reads00 channels 217 292 389 572 972 982 1065 1066 1182 1370 1452 1543 1732 1776 1848 2095 2281 2502 2587 2733 2765 3242 3725 3727 4002 4525 4622
at_slots channel-classes00 channels 292 572 972 982 1066 1182 1370 1452 1543 1776 2095 2281 2502 2733 3242 3725 3727 4002
at_slots channel-edges00 channels 811 1148 1265 1274 1301 1409 1460 1463 2028 2180 2327 2411 2618 2759 2796 2875 2985 3038 3080 3144 3280 3438 4446 4598 4728
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-channels00 \
  --runtime-java "$JAVA_HOME/bin/java" --runtime-java "$JDK21/bin/java" --runtime-java "$JDK25/bin/java" channels
# Restore integration/ from fe5fe38e and add Owner.kt, Lookup.kt and the hidden input and diagnostics from 70929fa0.
at_slots entry-call00 hidden 5 126 303 358 390 500 525 551 568 851 1036 1262 1287 1307 1432 1623 1697 1954 2159 2184 2339 2368 2423 2619 2993 3092 3142 3223 3294 3410 3434 3486 3512 3619 3920 3948 3985 4375 4646
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-entry00 \
  --runtime-java "$JAVA_HOME/bin/java" --runtime-java "$JDK21/bin/java" --runtime-java "$JDK25/bin/java" hidden
# Use the b3864986 compiler and start with its integration/ for actions-original01.
at_slots actions-original01 actions 62 209 355 504 695 1759 1832 2528 2761 2952 3200 3258 3561 3566 3747 4534
# Replace integration/ with c036d4a7 and apply Actions.kt, the input and diagnostics from 1be1dc50.
at_slots actions-flags01 actions 62 209 355 504 695 1630 1759 1832 2528 2761 2952 3185 3200 3258 3561 3566 3747 4061 4534
at_slots actions-kept01 actions 72 119 144 331 955 1085 1247 1438 1469 1602 1864 2027 2062 2209 2274 2482 2611 2874 3000 3100 3150 3158 3351 3510 3655 3759 3938 4010 4205 4256 4267 4396 4426 4475 4520
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-actions01 \
  --runtime-java "$JAVA_HOME/bin/java" --runtime-java "$JDK21/bin/java" --runtime-java "$JDK25/bin/java" actions
# Restore integration/ from 8a64bc3d for shelf-views and reified. For column-labels use b3864986 with the input from 895b5611 as above.
at_slots shelf-prior01 shelf-views 58 558 1562 2998 3119 4228
at_slots shapes-earlier01 reified 4367
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-shapes-earlier01 \
  --runtime-java "$JAVA_HOME/bin/java" --runtime-java "$JDK21/bin/java" --runtime-java "$JDK25/bin/java" reified
at_slots columns-prior01 column-labels 4724
# Start again at b3864986.
at_slots decoder-prior01 generic-registry 1151 1441 1455 1507 2179 3776 4087
# Use integration/ from c036d4a7 with Decoders.kt and its profile from 8acde3b0.
at_slots decoder-both01 generic-registry 1151 1441 1455 1507 2179 3776 4087
at_slots decoder-kept01 generic-registry 137 319 462 1030 1138 1263 1841 2058 3500 3565 3754 3904 4344 4546 4664
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-decoder01 \
  --runtime-java "$JAVA_HOME/bin/java" --runtime-java "$JDK21/bin/java" --runtime-java "$JDK25/bin/java" generic-registry
# Restore b3864986 before measuring the original directory reader.
at_slots typeflags-before01 release-parents 146 321 816 1464 2645 2697 2811 2883 3712 4190 4308
# Use integration/ from 1be1dc50 plus CourierReader.kt, input and diagnostics from 4e633d44.
at_slots typeflags-new01 release-parents 146 321 816 1464 2645 2697 2811 2883 3712 4190 4308
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-typeflags01 \
  --runtime-java "$JAVA_HOME/bin/java" --runtime-java "$JDK21/bin/java" --runtime-java "$JDK25/bin/java" release-parents
# Use integration/ from 8acde3b0 plus TransferQueue.kt, input and diagnostics from 4fa9694a.
at_slots send-form01 transfers 304 1168 1766 2901 3713
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-send-form01 \
  --runtime-java "$JAVA_HOME/bin/java" --runtime-java "$JDK21/bin/java" --runtime-java "$JDK25/bin/java" transfers
# Restore b3864986. For runtime checks use compiler_oracle_modes.py from 8a64bc3d.
at_slots pick-exact01 exact-lookup 82 1909 2236 3680 4158
at_slots pick-permits01 access-grants 1119 1395
at_slots pick-raw01 raw-types 320 972 2387 3072 3238 3725
at_slots pick-providers01 store-providers 1073 1408 1423 1604 2306 2321 2322 2413 2640 3297 3317 4046 4319
at_slots pick-static-calls01 static-receiver 62 1119 1395 2528 3258 3930 4442
at_slots pick-ledger-calls01 ledger-totals 62 1119 1395 2528 3258 3930 4442
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-pick-exact01 \
  --runtime-java "$JAVA_HOME/bin/java" --runtime-java "$JDK21/bin/java" --runtime-java "$JDK25/bin/java" exact-lookup
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-permits01 \
  --runtime-java "$JAVA_HOME/bin/java" --runtime-java "$JDK21/bin/java" --runtime-java "$JDK25/bin/java" access-grants
# Use the same snapshots as actions-flags01, orders-list22 and tag-lookup23 respectively.
at_slots pick-flags01 actions 680 1119 1395 1821 1957 3230
at_slots pick-static01 static-orders 680 1821 1957 3230
at_slots pick-local01 local-rows 754 1132 1501 1604 1623 2322 2640 2980 3297 3303 3378
# Use integration/ from 4fa9694a plus AccessGrants.kt, its input, library and diagnostics from 3a4d2a6f.
at_slots card-read06 access-grants 242 243 655 847 1334 1395 1828 1834 1860 1973 2115 2442 2540 2725 2950 3069 3192 3256 3331 3487 3609 3614 3637 4221 4650 4703
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-card-read06 \
  --runtime-java "$JAVA_HOME/bin/java" --runtime-java "$JDK21/bin/java" --runtime-java "$JDK25/bin/java" access-grants
# Use the same snapshot as reference-zw.
at_slots enum-prior03 array-roles 723 830 1118 1297 1593 1698 2074 2168 2833 4172
# Use integration/ from ebb50ffa plus ArrayRoles.kt, its input and diagnostics from 4240cfdf.
at_slots enum-read03 array-roles 723 830 1118 1297 1593 1698 2074 2168 2833 4172
at_slots enum-kept03 array-roles 797 827 842 1250 1418 1549 1660 1679 1680 1813 1884 1943 2103 2178 2577 2614 2870 3232 3429 3554 3908 3981 4113
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-enum03 \
  --runtime-java "$JAVA_HOME/bin/java" --runtime-java "$JDK21/bin/java" --runtime-java "$JDK25/bin/java" array-roles
# Start with b3864986.
at_slots invoice-prior02 invoice-defaults 25 1416 1479 2574 2654 3519 3851 4363 4584
at_slots depot-shape02 binary-arguments 680 1821 1957 2387 2415 3072 3230 4087
# Use integration/ from ebb50ffa with the invoice sources, input and diagnostics from 95d8a39d.
at_slots invoice-change02 invoice-defaults 25 73 677 754 1132 1416 1479 1501 2047 2574 2654 2980 3303 3378 3519 3851 4363 4584
at_slots invoice-extra02 invoice-defaults 1001 1174 1772 2053 2152 2365 2370 3678 4067 4652
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-invoice02 \
  --runtime-java "$JAVA_HOME/bin/java" --runtime-java "$JDK21/bin/java" --runtime-java "$JDK25/bin/java" invoice-defaults
# Start again with integration/ from ebb50ffa and only BinaryArguments.kt from 37555bb1.
at_slots foreign-guard02 binary-arguments 124 471 591 680
at_slots foreign-rest02 binary-arguments 698 793 1633 1788 1917 2019 2041 2244 2492 2530 2551 2814 2920 3091 3193 3332 3377 3579 3811 3900 3943 3954 4140 4213 4386 4402 4721
# Use integration/ from 018a534a with BinaryArguments.kt from 37555bb1 and its diagnostic contract from 6193143a.
at_slots query-reports02 binary-arguments 82 124 471 591 680 1909 2236 2703 2897 3390 3460 3921 4158 4225
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-binary02 \
  --runtime-java "$JAVA_HOME/bin/java" --runtime-java "$JDK21/bin/java" --runtime-java "$JDK25/bin/java" binary-arguments
# Use the same input as screen-keys.
at_slots schema-before02 route-order 1132 1501 3303 3378
# Use integration/ from 018a534a with both route-order sources and the response from b88b1642.
at_slots schema-paired02 route-order 31 151 210 754 914 1132 1223 1291 1501 1668 1708 1920 1956 2303 2980 3181 3303 3378 4632
at_slots schema-parents02 route-order 292 389 1021 1151 1265 1409 1441 1455 1634 1792 1848 2028 2095 2413 2587 2765 2875 2889 2985 3529 3776 4046 4525 4622 4699
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-schema02 \
  --runtime-java "$JAVA_HOME/bin/java" --runtime-java "$JDK21/bin/java" --runtime-java "$JDK25/bin/java" route-order
# Use the same input as invoice-change02.
at_slots invoice-convert02 invoice-defaults 254 308 365 443 526 608 1027 1235 1336 1705 1749 1799 2003 2216 2622 2776 2818 2938 2974 3184 3596 4001 4326 4445 4479 4562
# Use the same input as schema-paired02.
at_slots screen-roles-before02 route-order 2502
# Use integration/ from b88b1642 plus ScreenLayout.kt, RouteOrder.kt and compiler_profile_inputs.py from cd99d974.
at_slots screen-roles02 route-order 217 972 1265 1266 1455 1732 2095 2220 2413 2502 2985 3378 3725 3792 3942 4046
at_slots screen-roles-keep02 route-order 31 151 210 1132 1291 1501 1956 3181 3303 4632
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-screen-mark02 \
  --runtime-java "$JAVA_HOME/bin/java" --runtime-java "$JDK21/bin/java" --runtime-java "$JDK25/bin/java" route-order
# Use the current fixtures at c6b937aa for these three inputs.
at_slots parent-edges03 parent-rows 126 147 851 1623 1840 1895 2050 3092 3142
at_slots loads-guard03 stock-levels 591 1119 3930
at_slots depots-guard03 depot-routes 591 1119 3930
# Use the same input as screen-roles02.
at_slots form-tags-before03 route-order 972 3258 3725
# Use integration/ from 5f3c0e0c plus ScreenLayout.kt, RouteOrder.kt and compiler_profile_inputs.py from c6b937aa.
at_slots form-extras03 route-order 144 972 1040 1864 2482 2502 2874 3158 3258 3725
at_slots form-extras-keep03 route-order 31 151 210 1132 1291 1501 1956 3181 3303 3378 4632
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-form-extras03 \
  --runtime-java "$JAVA_HOME/bin/java" --runtime-java "$JDK21/bin/java" --runtime-java "$JDK25/bin/java" route-order
# Use integration/ from ff6667f4 plus PrivateOwner.kt, PrivateQueries.kt, compiler_profile_diagnostics.py and compiler_profile_inputs.py from 6641f75c.
at_slots tables-paired03 private-table 34 189 500 551 568 613 703 1622 1712 1782 2939 3294 3721 3987 4354 4418 4676
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-tables03 \
  --runtime-java "$JAVA_HOME/bin/java" --runtime-java "$JDK21/bin/java" --runtime-java "$JDK25/bin/java" private-table
# Use the same input snapshots as query-reports02, abstract-reviewed and shapes-earlier01 respectively.
at_slots replay-binary-arguments03 binary-arguments 698 793 1633 1788 1917 2019 2041 2244 2492 2530 2551 2814 2920 3091 3193 3332 3377 3579 3811 3900 3943 3954 4140 4213 4386 4402 4721
at_slots replay-abstract03 abstract 448 1241 1542 1605 2008 2380 2708 2719 3416 3451 3823
at_slots replay-reified03 reified 1037 2888 4606 4723
# Use the repeat-facade checkout with mutationAdapters and the adapter-inclusive pin.
at_slots replay-facades03 facades 52 1199 3347 4026 4571
# Return to the ordinary plan without adapters for subsequent trials.
# Use the tables-paired03 checkout for the original defaults fixture.
at_slots delivery-before03 defaults 76 1129 1941 3056 3373 3402 3695 4155 4279
at_slots delivery-wrap-before03 defaults 608
# Use integration/ from 9b84411b plus Defaults.kt, compiler_profile_diagnostics.py and compiler_profile_inputs.py from 3807b46f.
at_slots delivery-values03 defaults 76 1129 1941 3056 3373 3402 3695 4155 4279
at_slots delivery-wrap03 defaults 254 308 365 526 553 608 755 1027 1570 1799 1878 2003 2622 2776 2938 2971 2999 3184 3345 4326 4562 4735
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-delivery03 \
  --runtime-java "$JAVA_HOME/bin/java" --runtime-java "$JDK21/bin/java" --runtime-java "$JDK25/bin/java" defaults
# Use the parcel-name23 checkout for the next two selections.
at_slots ship-methods04 courier-calls 444 603 2420 3983
at_slots ship-dispatch04 courier-calls 451 673 1110 1305 1636 1979 2441 2605 2926 3025 4143 4186 4434
# Use the bills-inventory, form-extras-keep03 and gates-turn22 checkouts respectively.
at_slots bill-shapes04 bill-totals 229 301 359 373 606 787 815 1226 1238 1329 2902 2982 3187 3490 3740 3815 3856 3995 4047 4154
at_slots labels-reader04 route-order 434 1009 1148 1460 2077 2213 2327 2537 3038 3166 3438 3618 3671 4087 4242 4273 4446 4557 4598
at_slots field-loads04 gate-settings 313 453 756 1332 1850 4144 4265
# Use the station-visible checkout.
at_slots station-static04 station-labels 313 392 453 714 756 1118 1236 1299 1850 2092 2168 2912 3138 3238 4172
# Use the factory-menus checkout.
at_slots registry-metadata04 menu-registry 126 147 224 736 918 1182 1623 1840 2873 2912 3142 3445 3496 4013 4132
at_slots registry-record04 menu-registry 1031 1736 1895 2050 4157
# Use the query-reports02 checkout.
at_slots reopen-binary-arguments04 binary-arguments 110 1407 2724 2966 3532 4138 4620
# Use the tables-paired03 checkout.
at_slots reopen-private-table04 private-table 358 4738
# Use the tag-lookup23 checkout.
at_slots reopen-local-rows04 local-rows 0 736 1269 4132
# Use the entry-call00 checkout.
at_slots reopen-hidden04 hidden 1782
# Use the paths-zw00 checkout.
at_slots reopen-internal-paths04 internal-paths 77 116 688 689 1053 1128 1786 1888 2017 2113 2541 2717 2727 2788 2863 3588 4013 4146 4160 4196 4268 4638 4667
# Use the invoice-change02 checkout.
at_slots reopen-invoice-defaults04 invoice-defaults 2704
# Use the repeat-text checkout.
at_slots reopen-text-relays04 text-relays 3059
# Use the delivery-values03 checkout.
at_slots reopen-defaults04 defaults 826 1208 1261 1666 1822 1847 2173 2512 2714 2850 3126 3275 3362 3364 3371 3783 4689
# Use the typeflags-new01 checkout.
at_slots reopen-release-parents04 release-parents 2658 3006 3376 3533 4247
# Use the ticket-keys-now checkout.
at_slots reopen-ticket-keys04 ticket-keys 2658 3006 3376 3533 4247
# Use the chart-parents checkout.
at_slots reopen-chart-labels04 chart-labels 405 715 2710 3408 4243 4550
# Use the calendar23 checkout.
at_slots reopen-java-arrays04 java-arrays 1148 3038 3059
# Use the gates-turn22 checkout.
at_slots reopen-gate-settings04 gate-settings 1540 2447 3129 4271
# Use the columns-prior01 checkout.
at_slots reopen-column-labels04 column-labels 2953
# Use the ticket-final22 checkout.
at_slots reopen-enum-layers04 enum-layers 453 826 1666 2850 4689
# Use the form-extras03 checkout.
at_slots reopen-route-order04 route-order 86
# Use the bills-inventory checkout.
at_slots reopen-bill-totals04 bill-totals 4540
# With mutationAdapters, use repeat-facade, lite-owners-final and prices-final23 respectively.
at_slots reopen-facades04 facades 3901
at_slots reopen-lite-owners04 lite-owners 3112 3901
at_slots reopen-lite-parents04 lite-parents 3112 3901
# Return to the ordinary plan without adapters for subsequent trials.
# Use b3864986 for these three selections.
at_slots groups-markers04 marker-edges 126 816 1623 3092 3142 4308
at_slots marker-publish04 marker-edges 358 500 1036 1287 2253 2368 2453 2652 2993 3191 3294 3453 4038 4214 4502
at_slots orders-shape04 static-orders 28 440 960 1706 3461 3653 4580
# Use the tables-paired03 checkout.
at_slots tables-publish04 private-table 126 500 1036 2993 3294
# Use integration/ from d312ae31 with PrivateQueries.kt, compiler_profile_diagnostics.py and compiler_profile_inputs.py from 06c66f9d.
at_slots routes-ambiguous04 private-table 34 126 189 500 551 568 613 703 1036 1622 1712 1782 2939 2993 3294 3721 3987 4354 4418 4676
at_slots routes-remaining04 private-table 358 4738
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-ambiguous-zw04 \
  --runtime-java "$JAVA_HOME/bin/java" --runtime-java "$JDK21/bin/java" --runtime-java "$JDK25/bin/java" private-table
# Use integration/ from fa8728f3 with ScreenLayout.kt, RouteOrder.kt and compiler_profile_inputs.py from 9907bebc.
at_slots screen-statics04 route-order 31 144 151 210 972 1040 1118 1132 1291 1501 1864 1956 2168 2482 2502 2754 2874 3158 3181 3258 3303 3378 3725 4172 4485 4632
at_slots screen-extra04 route-order 86 1148 1460 2077 2213 2537 3038 3166 3618 3671 4273 4598
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-views-zw04 \
  --runtime-java "$JAVA_HOME/bin/java" --runtime-java "$JDK21/bin/java" --runtime-java "$JDK25/bin/java" route-order
# Use b3864986 unchanged.
at_slots schedule-static-orders04 static-orders 276 662 721 1449 2108 2144 2399 2738 2990
at_slots next-static-orders05 static-orders 1280 1915 3225 4398
at_slots next-exact-lookup05 exact-lookup 63 1746 1758 2631 3390 3869
# For these seven inputs use the matching reopen-<profile>04 checkout.
at_slots schedule-bill-totals04 bill-totals 162 1402 2973 2987 3018 3890 4198
at_slots schedule-gate-settings04 gate-settings 846 909 1379 1743 1890 1893 3252 3723 3860
at_slots schedule-column-labels04 column-labels 3549 4589
at_slots schedule-chart-labels04 chart-labels 1149 1283 1348 1901 2698 3425 3563 3950 4706
at_slots schedule-binary-arguments04 binary-arguments 1119 2118 3246 3506
at_slots schedule-defaults04 defaults 199 227 908 1592 3094 4545
at_slots schedule-java-arrays04 java-arrays 792 1265 1543 1675 1964 2733 4626 4693
# Use card-read06, channel-classes00, enum-read03 and decoder-both01 respectively.
at_slots schedule-access-grants04 access-grants 463 681 1166 1174 1270 1368 1552 1621 1669 2053 2202 2365 2370 2556 3539 3652 3852 4067 4188
at_slots schedule-channels04 channels 1145
at_slots schedule-array-roles04 array-roles 112 239 350 869 1424 1571 2333 2907 3094 3407 3442 3493 3793 3818 4322 4334 4544
at_slots schedule-generic-registry04 generic-registry 4626
# Use gauge-others23 and actions-flags01 respectively.
at_slots schedule-erased-gauges04 erased-gauges 2816
at_slots schedule-actions04 actions 2545 3355
# Use invoice-change02 for both.
at_slots next-invoice-defaults05 invoice-defaults 199 678 1228 3543 4412
at_slots invoice-rest05 invoice-defaults 472 541 979 1659 2049 3213 3817 3990 4572
# Use station-static04, histogram-zw, screen-statics04 and kilograms23 respectively.
at_slots next-station-labels05 station-labels 1332 4206 4365
at_slots next-histogram-keys05 histogram-keys 123 3312
at_slots next-route-order05 route-order 62 1066 2528 2949 3242
at_slots parcel-entry05 parcel-rates 62 209 504 680 695 967 1119 1821 1957 2263 2474 2528 3200 3230 3930
# Use b3864986 with mutationAdapters and verify the adapter-inclusive digest.
at_slots serialize-layout04 serialization 28 59 62 440 960 1706 2474 2528 2559 2738 2798 3461 3653 4423 4580
at_slots serialize-keep05 serialization 731 2114 3456 3798
# Return to the ordinary plan for subsequent trials.
# Use b3864986 unchanged.
at_slots receipt-prior05 static-orders 62 2528 3785 4442
at_slots shelf-plain05 collection-views 111 615 1151 1189 1265 1441 1455 1670 1921 2387 2589 2985 3035 3072 3725 4255
at_slots shelf-older05 collection-views 1197 1949 3513 4266 4344 4626
# Use integration/ from b0d2a4cc with StaticOrders.kt, compiler_profile_diagnostics.py and compiler_profile_inputs.py from d6baac56.
at_slots receipt-read05 static-orders 62 662 721 775 1104 1345 2144 2528 2599 2990 3450 3455 3540 3605 3785 4442
at_slots receipt-more05 static-orders 81 96 276 514 1280 1369 1449 1577 1769 1915 2108 2399 2738 2906 3225 3234 3324 3846 4398
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-receipt-zw05 \
  --runtime-java "$JAVA_HOME/bin/java" --runtime-java "$JDK21/bin/java" --runtime-java "$JDK25/bin/java" static-orders
# Start again from b0d2a4cc. Apply only the changes from d6baac56..e246e189 to CollectionViews.kt,
# compiler_profile_diagnostics.py and compiler_profile_inputs.py.
at_slots shelf-equals05 collection-views 1197 1265 2985 3725 4266 4344
at_slots shelf-equal-rest05 collection-views 111 615 1151 1189 1441 1455 1670 1921 1949 2387 2589 3035 3072 3513 4255 4626
at_slots shelf-2537-05 collection-views 2537
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-equals-zw05 \
  --runtime-java "$JAVA_HOME/bin/java" --runtime-java "$JDK21/bin/java" --runtime-java "$JDK25/bin/java" collection-views
# Use the same checkout as the indicated selection for each input.
# schedule-gate-settings04
at_slots trial-gate-settings05 gate-settings 268 2425 2524 3020 3251 4560
# schedule-bill-totals04
at_slots trial-bill-totals05 bill-totals 165 838 1762 2357 2408 2484 2578 2742 3824 4284 4407
# registry-record04
at_slots trial-menu-registry05 menu-registry 1772 2111 2230 2962 3701 3933
# schedule-column-labels04
at_slots trial-column-labels05 column-labels 385 2246
# schedule-access-grants04
at_slots trial-access-grants05 access-grants 752 1731 2446 2775 4441
# class-retention23
at_slots trial-class-queries05 class-queries 849 3527
# stock-full00
at_slots trial-stock05 stock 1777 1905 2122 2515
# schedule-erased-gauges04
at_slots trial-erased-gauges05 erased-gauges 1023 2001 3795
# ship-dispatch04
at_slots trial-courier-calls05 courier-calls 2647 4215
# schedule-binary-arguments04
at_slots trial-binary-arguments05 binary-arguments 3248 3930
# schedule-defaults04
at_slots trial-defaults05 defaults 3271
# invoice-change02
at_slots invoice-factory05 invoice-defaults 81 177 224 325 376 424 466 697 862 918 1381 2448 2464 2550 2787 2873 2906 3154 3172 3445 3496 3761 3774 3993 4075 4122 4333
# Use b3864986 unchanged. Slot 3172 was not paired on this input.
at_slots policy-before05 live-policy 177 325 376 424 466 697 2550 3154 3993 4637
# Use integration/ from e9bd2fa6 with PolicyReader.kt, compiler_profile_diagnostics.py and compiler_profile_inputs.py from 511f8ca2.
at_slots policy-read05 live-policy 177 325 376 424 466 697 2550 3154 3172 3993 4637
at_slots policy-extra05 live-policy 826 862 1073 1408 1423 1666 2321 2388 2448 2850 3317 3774 4122 4689
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-policy-zw05 \
  --runtime-java "$JAVA_HOME/bin/java" --runtime-java "$JDK21/bin/java" --runtime-java "$JDK25/bin/java" live-policy
# Use b3864986 unchanged.
at_slots outer-base05 outer-local 209 504 1139 1500 1604 2322 2640 3297 4534
at_slots class-sizes05 class-queries 209 504 911 1021 1604 1634 1772 1965 2322 2640 3094 3114 3297 3454 3776 4503 4534
at_slots class-emit05 class-queries 863 910 1007 1967 2022 2124 2346 2721 3475 3509 3893 4100
at_slots transit-fields05 transit-labels 66 100 188 280 426 635 770 908 983 1123 1142 1631 1761 1963 2307 2405 2465 2538 2609 2675 2946 3094 3365 3374 3436 3534 3615 3947 4004 4088 4325 4346 4600 4619
# Use integration/ from 511f8ca2 with OuterLocal.kt, compiler_oracle_modes.py,
# compiler_profile_diagnostics.py and compiler_profile_inputs.py from 3a57cc00.
at_slots outer-rows05 outer-local 209 504 1139 1500 1604 2322 2640 3297 4534
at_slots outer-reopen05 outer-local 1662 3383 4687
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-rows-zw05 \
  --runtime-java "$JAVA_HOME/bin/java" --runtime-java "$JDK21/bin/java" --runtime-java "$JDK25/bin/java" outer-local
# Use integration/ from a25fc3c7 with RouteContract.kt, compiler_profile_diagnostics.py and compiler_profile_inputs.py from 47ba26bb.
at_slots route-values05 route-contract 1408 1423 2321 2388 3094 3317
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-route-mirror-zw05 \
  --runtime-java "$JAVA_HOME/bin/java" --runtime-java "$JDK21/bin/java" --runtime-java "$JDK25/bin/java" route-contract
```

Run the failure separately on a fresh `b3864986` checkout. Preserve the merge exit code and both marked application logs.

```bash
select_plan 9c62d120aa1693f6337c2185e772c19a0016a29976f0cde666a361092d5809f9
at_slots extra18-archived-annotations archived-annotations 775 1104 1105 3154 4450
```

On `ff944698` run

```bash
select_plan abc53d135a240d2f8f1e27cd768c1f43f989c387f6a5b21eb16993df6d197e81
at_slots forward-slots slots 63 169 203 242 504 719 1327 1519 1770 2018 2067 2484 2742 3080 3266 3470 3710 3888 3921 4275 4507 4553
at_slots forward-omissions omissions 63 169 203 242 504 719 1327 1519 1770 2018 2067 2484 2742 3080 3266 3470 3710 3888 3921 4275 4507 4553
at_slots forward-masks masks 63 169 203 242 504 719 1327 1519 1770 2018 2067 2484 2742 3080 3266 3470 3710 3888 3921 4275 4507 4544 4553
at_slots forward-old binary-arguments 63 96 169 203 242 504 719 913 1327 1519 1770 2018 2067 2484 2742 3080 3266 3470 3710 3888 3921 4174 4275 4474 4507 4553 4650
at_slots forward-defaults defaults 719 1770 2018 2067 3470 4275 4553
at_slots forward-bridges bridges 719 1770 2018 2067 2484 3470 4275 4553
# Add Dispatches.kt and its input and diagnostic entries from d6a04708.
at_slots forward-bind dispatch-orders 63 96 169 203 242 504 719 913 1327 1519 1770 2018 2067 2484 2742 3080 3266 3269 3470 3710 3888 3921 4174 4275 4474 4507 4553 4650
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-zx-dispatch dispatch-orders
# Start again at ff944698 with Dispatches.kt and its input and diagnostic entries from f1b94664.
at_slots forward-safe dispatch-orders 63 96 169 203 242 504 719 913 1327 1519 1770 2018 2067 2484 2742 3080 3266 3269 3470 3710 3888 3921 4174 4275 4474 4507 4553 4650
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-zx-dispatchsafe dispatch-orders
```

On `6c54511f` run

```bash
select_plan 85124085b938e7f8188ff15d1e89def937c75656d54bfc7d7dfdcc6751627e34
at_slots forward-depot depot-routes 96 719 913 1770 2018 2067 3470 4174 4275 4474 4553 4650
at_slots relay-recheck text-relays 2686 4022
at_slots warning-recheck job-index 4273
# Add Tickets.kt and its input and diagnostic entries from 871f680f.
at_slots ticket-recheck ticket-keys 513 573 751 2045
# Start again at 6c54511f with Station.kt and its input and diagnostic entries from f291b97b.
at_slots label-recheck station-labels 1758 4327
# Start again at 6c54511f with Dispatches.kt and its input and diagnostic entries from d6a04708.
at_slots forward-again dispatch-orders 63 96 169 203 242 504 719 913 1327 1519 1770 2018 2067 2484 2742 3080 3266 3269 3470 3710 3888 3921 4174 4275 4474 4507 4553 4650
# Start again at 6c54511f.
at_slots rates-old static-orders 450 611 867 952 1485 1518 1673 1736 1831 1898 1983 2081 2447 2974 3181 3268 3536 3598 3602 3793 3876 3880 3999 4065 4262 4280 4320 4467 4480 4549 4569 4618 4651
at_slots rates-sales ticket-sales 450 483 611 867 1485 1736 1747 1831 1983 2447 2457 2974 3181 3268 3536 3602 3880 3999 4065 4320 4467 4480 4549 4569 4618 4651
# Add ParcelRates.kt and its input and diagnostic entries from 9e078dab.
at_slots rates-checks parcel-rates 450 483 611 867 952 1485 1518 1673 1736 1747 1831 1898 1983 2081 2447 2457 2974 3181 3268 3536 3598 3602 3793 3876 3880 3999 4065 4262 4280 4320 4415 4467 4480 4549 4569 4618 4651
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-zy-parcel parcel-rates
# Start again at 6c54511f. Add the array-roles input and observations from 087d89e4.
at_slots reference-zy array-roles 1551 2101 2578
# Add projected-keys and its contract from 60c64e25 to 6c54511f.
at_slots projected-zy projected-keys 994 1649
# Add histogram-keys and its contract from f9a573e8 to 6c54511f.
at_slots histogram-zy histogram-keys 2151 3094 3507 4152
# Add lite-parents from 23e5a804 to 6c54511f with mutationAdapters.
# Verify adapter-inclusive digest 83823ec639ea138f1a41504521030306da0a52f5c147176754b1bfc32fdc1518.
at_slots parents-zy lite-parents 361 1026 1215 1657 2232 2765 4036 4053 4615
```

On `63d2cb69` run

```bash
select_plan 3db7af89783f94e3a88d8bf8a541516560cfb60f9e130d5733f29af188050c48
at_slots entry-actions actions 380 678 1184 2063 2389 2573 3099 3152 3610 4017 4022 4545
at_slots entry-owners method-owners 119 380 678 1184 1190 1292 1423 1469 1965 2063 2280 2360 2489 2573 2595 2958 3099 3152 3610 4017 4022 4434 4545
at_slots entry-couriers courier-calls 380 678 1184 1292 2063 2360 2573 3099 3152 3610 4017 4022 4545
at_slots entry-arguments binary-arguments 380 678 1184 2063 2389 3099 3152 3610 4017 4022 4545
at_slots entry-gauges erased-gauges 380 678 1184 1292 1423 1469 2063 2280 2489 2573 2595 3099 3152 3610 4017 4022 4434 4545
# Add Stamps.kt and its input and diagnostic entries from 8187731b.
at_slots entry-stamp stamp-methods 380 678 1184 1190 1292 1423 1469 1965 2063 2280 2360 2489 2573 2595 2958 3024 3099 3152 3533 3610 4017 4022 4434 4540 4545
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-xc-stamp2 stamp-methods
# Start again at 63d2cb69 with Stamps.kt and its input and diagnostic entries from f1b94664.
at_slots entry-safe stamp-methods 380 678 1184 1190 1292 1423 1469 1965 2063 2280 2360 2489 2573 2595 2958 3024 3099 3152 3533 3610 4017 4022 4434 4540 4545
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-xc-stampsafe stamp-methods
# Add the updated Couriers.kt and its input and diagnostic entries from cb15bc1e.
at_slots entry-services courier-calls 380 678 1184 1292 1423 1469 2063 2280 2360 2489 2573 2595 3099 3152 3610 4017 4022 4434 4545
at_slots entry-services-prior courier-calls 364 980 1616 3335 3450
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-xc-couriers3 courier-calls
```

On `ea345321` run

```bash
select_plan 8f07c7979262d370e08b417e23cc420a91bd3bfa5e9dc72f094bd754a2b12f70
# Add ParcelRates.kt and its input and diagnostic entries from 9e078dab.
at_slots rates-replay parcel-rates 1481 1824 1891 3803 4479 4631
# Start again at ea345321.
at_slots again-unindexed-members unindexed-members 789 809 815 1626 2749 2967
at_slots again-text-relays text-relays 285 1381 2618 2690 3248 4032
at_slots again-job-index job-index 4284
at_slots again-binary-arguments binary-arguments 2023 2973 3916 4114 4635
at_slots again-platform-types platform-types 1358 2420 3630 3661
# Add Tickets.kt and its input and diagnostic entries from 871f680f.
at_slots again-ticket-keys ticket-keys 506 566 748 2041
# Start again at ea345321 with Station.kt and its input and diagnostic entries from f291b97b.
at_slots again-station-labels station-labels 139 173 179 419 492 505 901 1039 1116 1205 1473 1550 1557 1699 1752 1852 1916 1991 2526 2803 3050 3322 3466 3564 3615 3677 3801 3830 3921 4047 4325 4339 4730
# Start again at ea345321 with Stamps.kt and its input and diagnostic entries from 8187731b.
at_slots again-stamp stamp-methods 1423 1965 3099 3610
# Start again at ea345321.
at_slots shelf-old related-indexed 38 56 281 475 522 553 558 751 811 957 1444 1548 1559 2014 2213 2293 2627 3002 3117 3144 3153 3205 3657 3692 4188 4240 4338
at_slots shelf-unindexed unindexed-members 56 281 3144 3205 4338
at_slots shelf-job job-index 56 281 3144 3205 4338
at_slots bills-masks masks 129 512 2301 4633
# Add Shelves.kt, its profile, diagnostics and the two mode contracts from 1e1f6f5e.
at_slots shelf-read shelf-views 18 38 56 281 475 522 558 751 811 957 1444 1525 1559 1835 2014 2213 2336 3002 3117 3144 3153 3205 3657 3715 4188 4240 4338
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-xd-shelves3 shelf-views
# Start again at ea345321 with Bills.kt and its input and diagnostic entries from ea247c15.
at_slots bills-wide bill-totals 129 512 870 878 967 2301 2325 4586 4607 4633
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-xd-wide2 bill-totals
# Start again at ea345321. Use the original reified contract through shapes-token.
at_slots shapes-prior bindings 443 963 1705 3180 3476 4382 4599 4652
at_slots shapes-ordinary bindings 1849 1851 3397
at_slots shapes-access accessors 443 963 1705 1849 1851 3180 3397 3476 4382 4599 4652
at_slots shapes-token reified 443 963 1705 3180 3476 4382 4599 4652
# Apply the reified diagnostic contract from fa84cd0b.
at_slots shapes-reified reified 443 963 1705 3180 3476 4382 4599 4652
at_slots shapes-history reified 1041 1849 1851 2892 3397 4627 4746
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-xd-reified reified
# Start again at ea345321.
at_slots headers-previous binary-labels 30 54 102 138 230 542 653 1167 1208 1413 1868 1915 2229 2317 2346 2683 2693 2858 2936 3042 3388 3932 4252 4301 4729
at_slots headers-early abstract 851 915 1892 3252 3740 3873 4580 4747
at_slots headers-contract member-contract 1175 2176 3446 4551
# Add Headers.kt and the column-labels profile, binary dependency and diagnostics from 895b5611.
at_slots headers-lookup column-labels 30 102 138 542 653 851 915 1167 1413 1868 1892 1915 2229 2317 2683 2693 2858 2936 3042 3252 3388 3740 3873 3932 4301 4580 4729 4747
at_slots headers-getters column-labels 1175 2176 3446 4551
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-xd-header2 column-labels
# Start again at ea345321.
at_slots lineage-old internal-paths 114 691 692 1887 2015 2108 2544 2720 2729 2793 2864 4020 4157 4172 4282 4658 4691
at_slots shift-transfers transfers 2020 2039 2241 2747 3259 3331 4161
at_slots query-links links 82 1907 2235 2350 2394 2695 2793 3398 3697 4169 4265 4282 4616 4757
at_slots query-factories factory-keys 82 2235 2350 2695 3398 3697 4169 4616
at_slots live-retained replacement 806 835 1060 1284 2394 3697 3793 4308
# Start again at ea345321.
at_slots copy-plain array-roles 538 774 914 2308 2581 2813 4363
at_slots copy-old-24 array-roles 833 847 1001 1254 1419 1545 1657 1677 1678 1809 1883 1941 2098 2173 2237 2616 2872 3232 3440 3570 3923 3990 4124 4141
at_slots copy-old-lookup array-roles 162 568 630 837 992 1387 1658 1681 2568 2890 3093 3200 4312
at_slots copy-market market-local 1001 2237 4141
# Add the array-roles input and observations from 087d89e4.
at_slots copy-references array-roles 162 538 568 630 774 833 837 847 914 992 1001 1254 1387 1419 1545 1657 1658 1677 1678 1681 1809 1883 1941 2098 2173 2237 2308 2568 2581 2616 2813 2872 2890 3093 3200 3232 3440 3570 3923 3990 4124 4141 4312 4363
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-xd-array-roles array-roles
# Start again at ea345321.
at_slots class-key-base class-queries 378 686 876 992 1644 1658 1794 1888 1905 2844 3200 3885 3936 4324
at_slots class-key-history class-queries 112 131 817 818 1245 2196 2711 3498 3723
at_slots copy-old-keys annotation-keys 220 246 250 538 708 774 914 1012 1048 1450 1545 1790 1966 2098 2148 2260 2308 2581 2813 2851 3027 3097 4363
at_slots copy-standard defaults 774 2581 3518 4363
at_slots histogram-base annotation-keys 99 2227 2615 4163 4620
# Add projected-keys and its report contract from 60c64e25.
at_slots class-key-views projected-keys 378 686 876 992 1644 1658 1794 1888 1905 2844 3200 3885 3936 4324
at_slots projected-reports-current projected-keys 831
at_slots class-key-old projected-keys 112 131 817 818 1245 2711 3498 3723
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-xd-projected projected-keys
# Start again at ea345321. Add histogram-keys and its contract from f9a573e8.
at_slots histogram-probe histogram-keys 99 538 774 914 1450 1545 2098 2148 2227 2581 2615 2813 3097 3518 4163 4363 4620
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-xd-histogram histogram-keys
# Start again at ea345321. Add chart-labels from 7aeb5ec9 for the first pilot.
at_slots chart-labels-live chart-labels 2022 2026
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-xd-charts chart-labels
# Start again at ea345321.
at_slots live-class-changes replacement 1698 2438 2770 2883 3850 4210 4628
# With mutationAdapters, verify adapter-inclusive digest a97aa8cc1b6b00002df00bdb8250bd3df1fd73861d13750fb36caa297f1e7456.
# Add lite-parents from 23e5a804.
at_slots parents-live lite-parents 356 1024 1213 1652 2230 2770 4046 4063 4628
# Apply its 5e8712f6 update and the adapter-aware mode checker from 51d589a6.
at_slots traits-live lite-parents 140 356 1024 1213 1652 2230 2770 4046 4063 4628
at_slots traits-others lite-parents 2438 3850
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-xd-lip lite-parents
# Start again at ea345321 without adapters.
select_plan 8f07c7979262d370e08b417e23cc420a91bd3bfa5e9dc72f094bd754a2b12f70
at_slots sig-now-binary published-types 361 948 1221
# Apply Abstract.kt and its profile and diagnostic contract from 591235b0.
at_slots traits-abstract abstract 17 75 388 3959
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-xd-abs19 abstract
# Start again at ea345321. Add the menu-registry files and contracts from eec9c4eb.
at_slots menu-live-linked menu-registry 1756 1859 1898 2033 2055 2102 2133 2182 2498 2597 2745 3130 3239 3435 3550 3659 3757 4178 4353 4375
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-xd-links19 menu-registry
# Upgrade Menus.kt, MenuReader.kt and the menu-registry contract to 89ca5699.
at_slots factory-live menu-registry 309 888 1756 1859 1898 2033 2055 2102 2133 2182 2498 2547 2597 2745 3130 3239 3435 3550 3659 3675 3757 4178 4353 4375 4636
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-xd-ctor19 menu-registry
# Start again at ea345321.
at_slots labels-live print-registry 455 559 1447 2681 3373
# Add the two menu files, diagnostic contract, expected output and library settings from c7d4dad4.
at_slots menus-published menu-registry 77 114 162 185 309 610 691 692 888 1056 1204 1494 1756 1786 1859 1887 1898 2015 2033 2055 2102 2108 2115 2133 2182 2498 2544 2547 2597 2702 2720 2745 2864 3130 3239 3435 3550 3579 3616 3659 3675 3757 4172 4178 4209 4353 4375 4400 4538 4636 4658 4691 4696
at_slots menus-published-rows menu-registry 46 275 989 995 1156 1635 1816 2043 2470 2682 3424 3595 4381 4601 4611
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-xd-bars19 menu-registry
# Start again at ea345321.
# Apply ScreenLayout.kt, RouteOrder.kt and the route-order settings and diagnostics from 7344e791.
# This early variant fails some JDK and JAR combinations. Only the next variant is suitable for dispatch.
at_slots screen-published route-order 31 210 1297
# Upgrade both Kotlin files and the route-order contract to cb217e39.
at_slots screen-keys-current route-order 28 31 57 153 210 289 443 784 963 1276 1297 1349 1371 1620 1954 2476 3180 3476 3651 3671 3759 4512 4599 4652
at_slots screen-access-current route-order 38 84 88 157 414 726 751 957 964 1449 1705 1848 2021 2321 2894 2931 3001 3461 3652 4272 4755
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-xd-routes20 route-order
# Retain the compiler and replace integration/ with the snapshot from 8a64bc3d.
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/matrix-keys-current20 \
  --runtime-java "$JAVA_HOME/bin/java" --runtime-java "$JDK21/bin/java" --runtime-java "$JDK25/bin/java" route-order
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/matrix-projection-current20 \
  --runtime-java "$JAVA_HOME/bin/java" --runtime-java "$JDK21/bin/java" --runtime-java "$JDK25/bin/java" projection-views
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/matrix-schema-current20 \
  --runtime-java "$JAVA_HOME/bin/java" --runtime-java "$JDK21/bin/java" --runtime-java "$JDK25/bin/java" schema-update
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/matrix-menus-current20 \
  --runtime-java "$JAVA_HOME/bin/java" --runtime-java "$JDK21/bin/java" --runtime-java "$JDK25/bin/java" menu-registry
# Start again at ea345321.
at_slots access-live21 access-grants 209 354 503 697 1654 1758 2955 3199 3577 3582 4549 4725
at_slots mail-flags21 mail-annotations 592 664 952 1286 1761 2137 2225 2985 3426 3879 3907 4088 4347 4422 4467
at_slots repeat-factory22 factory-keys 3462
at_slots repeat-static22 publish-order 3756 4118
at_slots repeat-companions22 compatibility 1725 3425
# Retain the compiler and replace integration/ with the snapshot from 7eca40d6.
at_slots ticket-current22 enum-layers 1055 1946 2171 2433 2656 2896 2913 2914 2960 3008 3257 3572 3878 3909 3991 4605
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-ticket-xd22 \
  --runtime-java "$JAVA_HOME/bin/java" --runtime-java "$JDK21/bin/java" --runtime-java "$JDK25/bin/java" enum-layers
# Retain the compiler and replace integration/ with the snapshot from b65deeac.
at_slots gates-turn-now22 gate-settings 115 189 211 649 1350 1906 2830 2835 3264 4347
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-checkin-now22 \
  --runtime-java "$JAVA_HOME/bin/java" --runtime-java "$JDK21/bin/java" --runtime-java "$JDK25/bin/java" gate-settings
# Retain the compiler and replace integration/ with the snapshot from be5b1865.
at_slots turnstile-now23 ticket-sales 367 864 950 1481 1513 1668 1704 1824 1891 1978 2078 2626 2780 2806 3609 3617 3803 3887 3891 4205 4273 4291 4479 4631 4664
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-turnstile-now23 \
  --runtime-java "$JAVA_HOME/bin/java" --runtime-java "$JDK21/bin/java" --runtime-java "$JDK25/bin/java" ticket-sales
# Retain the compiler and replace integration/ with the snapshot from d8753445.
at_slots kilograms-now23 parcel-rates 367 864 950 1481 1513 1668 1824 1891 1978 2078 2626 2780 2806 3609 3803 3887 3891 4273 4291 4426 4479 4631 4664
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-kilos-now23 \
  --runtime-java "$JAVA_HOME/bin/java" --runtime-java "$JDK21/bin/java" --runtime-java "$JDK25/bin/java" parcel-rates
# Replace integration/ with the snapshot from fa3cd0a3.
at_slots calendar-now23 java-arrays 69 437 500 652 1027 1046 1305 1311 1393 1607 1930 1968 2556 2814 3086 3116 3236 3434 3451 3588 3664 3687 3763 3848 3986 4062 4076 4186 4189 4577 4602
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-clock-now23 \
  --runtime-java "$JAVA_HOME/bin/java" --runtime-java "$JDK21/bin/java" --runtime-java "$JDK25/bin/java" java-arrays
# Start again at ea345321.
at_slots class-retention-now23 class-queries 554 630 1412 1556 1573 1681 1935 2276 2699 2701 2950 3233
at_slots layer-old-now23 nested-defaults 630 1573 1681 2699
# Retain the compiler and replace integration/ with the snapshot from 8a64bc3d.
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-retain-now23 \
  --runtime-java "$JAVA_HOME/bin/java" --runtime-java "$JDK21/bin/java" --runtime-java "$JDK25/bin/java" class-queries
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-layer-now23 \
  --runtime-java "$JAVA_HOME/bin/java" --runtime-java "$JDK21/bin/java" --runtime-java "$JDK25/bin/java" nested-defaults
# Replace integration/ with the snapshot from ff6641cc and add LocalRows.kt and its input and diagnostic entries from 2e437f52.
at_slots tag-now23 local-rows 18 180 310 527 554 630 749 986 1140 1412 1416 1556 2102 2133 2182 2276 2610 2699 2787 2950 3669 3715 4145 4156 4192
at_slots tag-add-now23 local-rows 856 1726 1913 2042 3491 3876
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-local-now23 \
  --runtime-java "$JAVA_HOME/bin/java" --runtime-java "$JDK21/bin/java" --runtime-java "$JDK25/bin/java" local-rows
# Keep ea345321. Use integration/ from a6917b4b and Gauges.kt and its profile and diagnostics from 9018a965.
at_slots gauge-batches-now23 erased-gauges 53 60 70 93 270 332 473 587 684 848 1388 1537 1558 1612 1721 1818 1955 2933 3230 3346 3591 3602 3798 4059 4133 4245 4541 4643 4662
at_slots gauge-others-now23 erased-gauges 589 885 904 1704 2218 2676 2944 2996 3880 4096 4126
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-gauge-now23 \
  --runtime-java "$JAVA_HOME/bin/java" --runtime-java "$JDK21/bin/java" --runtime-java "$JDK25/bin/java" erased-gauges
# Return to the traits-live snapshot above with mutationAdapters.
at_slots prior-price-now23 lite-parents 60 2530 3258 3798
# Use integration/ from 9018a965 and LiteParents.kt and its profile and diagnostics from d8baccf8.
at_slots prices-final-now23 lite-parents 60 70 140 332 356 480 981 1024 1213 1652 1682 1721 1937 2230 2438 2530 2770 3258 3798 3850 4034 4046 4063 4069 4628
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-price-now23 \
  --runtime-java "$JAVA_HOME/bin/java" --runtime-java "$JDK21/bin/java" --runtime-java "$JDK25/bin/java" lite-parents
# Keep ea345321. Use integration/ from deec8cc0.
at_slots withdraw-first-now23 publish-order 42 802 1131 1200 1773 1939 2306 2572 2833 3059 3622 3728 4056
at_slots withdraw-more-now23 publish-order 174 3756 4118 4342
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-withdraw-now23 \
  --runtime-java "$JAVA_HOME/bin/java" --runtime-java "$JDK21/bin/java" --runtime-java "$JDK25/bin/java" publish-order
# Restore integration/ from d8baccf8.
at_slots prior-supply23 courier-calls 364 732 875 980 1133 1389 1423 1576 1616 1646 1776 1940 2146 2360 2687 2843 2868 2972 3335 3450 3817 4082 4384 4436 4550 4574 4575 4613
# Add Couriers.kt and its profile and diagnostics from e7efa932.
at_slots parcel-name-now23 courier-calls 732 875 1106 1133 1389 1576 1646 1776 1940 2146 2687 2843 2868 2972 3817 4082 4384 4436 4550 4574 4575 4613
at_slots supply-extra23 courier-calls 364 980 1190 1423 1616 2360 3024 3335 3450 3533 4540
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-supply-now23 \
  --runtime-java "$JAVA_HOME/bin/java" --runtime-java "$JDK21/bin/java" --runtime-java "$JDK25/bin/java" courier-calls
# Start again at ea345321.
at_slots store-headers-now00 store-providers 81 316 384 513 645 865 1182 1499 1764 2035 2221 2302 2439 2455 2651 2701 2756 2812 2907 3102 3532 3590 3729 3752 4345 4648
# Use integration/ from 8a64bc3d for the mode checks.
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-store-now00 \
  --runtime-java "$JAVA_HOME/bin/java" --runtime-java "$JDK21/bin/java" --runtime-java "$JDK25/bin/java" store-providers
# Start again at ea345321.
at_slots external-origins-now00 internal-paths 126 619 758 863 883 1060 1135 1170 1188 1500 1683 1964 2413 2545 2918 2984 3307 3387 3481 3541 3746 3926 4053 4308 4376
# Use integration/ from d8baccf8.
at_slots again-omissions00 omissions 63 170 202 240 497 1323 1514 2746 3084 3270 3722 3899 3934 4519
at_slots again-freight00 dispatch-orders 63 95 170 202 240 497 715 911 1323 1514 1765 2012 2064 2484 2746 3084 3270 3273 3480 3722 3899 3934 4185 4286 4486 4519 4566 4663
# Restore integration/ from d6af20e3. Add the internal-paths diagnostics from 3b609774.
at_slots paths-xd00 internal-paths 206 289 530 784 975 1007 1061 1284 1319 1403 1518 1529 1636 1645 1683 2084 2219 2625 2651 2667 2689 2695 2942 2974 3061 3288 3502 3565 3757 3840 3910 4077 4184 4230 4317
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-paths-xd00 \
  --runtime-java "$JAVA_HOME/bin/java" --runtime-java "$JDK21/bin/java" --runtime-java "$JDK25/bin/java" internal-paths
# Start again at ea345321.
at_slots external-access-now00 published-defaults 125 180 310 703 730 755 986 1101 1622 1899 2118 2276 2950 2964 3092 3139 3234 3299 3797 4006 4145
at_slots external-creators-now00 creator-rows 335 388 530 863 1101 1343 1403 1645 1839 2536 2667 2695 2898 3656 3797 3844 3912 4308
# Use integration/ from 8a64bc3d.
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-published-now00 \
  --runtime-java "$JAVA_HOME/bin/java" --runtime-java "$JDK21/bin/java" --runtime-java "$JDK25/bin/java" published-defaults
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-builders-now00 \
  --runtime-java "$JAVA_HOME/bin/java" --runtime-java "$JDK21/bin/java" --runtime-java "$JDK25/bin/java" creator-rows
# Use integration/ from 61147402 with Stock.kt and the stock input and diagnostics from fe5fe38e.
at_slots stock-full-now00 stock 207 261 265 585 631 804 908 925 1242 1365 1404 1502 1724 2183 2448 2670 3364 3394 3514 3696 4667
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-stock-now00 \
  --runtime-java "$JAVA_HOME/bin/java" --runtime-java "$JDK21/bin/java" --runtime-java "$JDK25/bin/java" stock
# Start again at ea345321 with integration/ from fe5fe38e.
# Add Channels.kt and the channels input and diagnostics from 24cdf6b2.
at_slots channel-classes-now00 channels 288 571 977 987 1069 1185 1373 1451 1540 1775 2090 2284 2502 2734 3241 3742 3744 4009
at_slots channel-edges-now00 channels 1306 2799 3141
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-channels-now00 \
  --runtime-java "$JAVA_HOME/bin/java" --runtime-java "$JDK21/bin/java" --runtime-java "$JDK25/bin/java" channels
# Restore integration/ from fe5fe38e and add Owner.kt, Lookup.kt and the hidden input and diagnostics from 70929fa0.
at_slots entry-call-now00 hidden 6 125 299 358 394 498 524 550 567 856 1040 1267 1293 1312 1433 1622 1697 1952 2153 2179 2339 2368 2423 2622 2997 3092 3139 3224 3297 3420 3447 3504 3529 3638 3935 3958 3993 4389 4669
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-entry-now00 \
  --runtime-java "$JAVA_HOME/bin/java" --runtime-java "$JDK21/bin/java" --runtime-java "$JDK25/bin/java" hidden
# Start again at ea345321. Use the same adapters as above for recheck-facades01 and recheck-lite-owners01.
at_slots recheck-batch-fields01 batch-fields 179 1260 1473 3615 4325
at_slots recheck-depot-routes01 depot-routes 295 371 1002
at_slots recheck-generic-registry01 generic-registry 137 314 1837 2056 3920 4688
at_slots recheck-job-index01 job-index 2372 2409 3321 3520 3739
at_slots recheck-raw-types01 raw-types 2690
at_slots recheck-scope01 scope 1472
at_slots recheck-stock-levels01 stock-levels 295 371 1002 2426 2509
at_slots recheck-unindexed-members01 unindexed-members 3462
at_slots recheck-facades01 facades 1472
# Use integration/ from 8a64bc3d.
at_slots recheck-lite-owners01 lite-owners 1610 2563
# Use the ea345321 compiler and integration/ from c036d4a7. Apply Actions.kt, the input and diagnostics from 1be1dc50.
at_slots actions-now01 actions 60 72 144 209 354 380 503 602 678 697 906 958 1087 1184 1599 1630 1758 1762 1827 1861 2060 2063 2205 2389 2453 2459 2483 2530 2573 2614 2764 2878 2924 2955 3004 3099 3152 3156 3185 3199 3258 3496 3577 3582 3610 3673 3682 3732 3773 4017 4022 4069 4218 4269 4281 4440 4532 4545 4549
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-actions-now01 \
  --runtime-java "$JAVA_HOME/bin/java" --runtime-java "$JDK21/bin/java" --runtime-java "$JDK25/bin/java" actions
# Start again at ea345321.
at_slots repeat-batch-fields01 batch-fields 492 1852 3050 3466 3801
# Use integration/ from c036d4a7 with Decoders.kt and its profile from 8acde3b0.
at_slots decoder-now01 generic-registry 137 314 463 1035 1141 1153 1269 1441 1454 1505 1837 2056 2174 3519 3581 3768 3787 3920 4096 4361 4563 4688
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-decoder-now01 \
  --runtime-java "$JAVA_HOME/bin/java" --runtime-java "$JDK21/bin/java" --runtime-java "$JDK25/bin/java" generic-registry
# Use integration/ from 1be1dc50 plus CourierReader.kt, input and diagnostics from 4e633d44.
at_slots typeflags-now01 release-parents 147 316 821 1464 2651 2701 2812 2887 3729 4203 4322
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-typeflags-now01 \
  --runtime-java "$JAVA_HOME/bin/java" --runtime-java "$JDK21/bin/java" --runtime-java "$JDK25/bin/java" release-parents
# Restore ea345321. For runtime checks use compiler_oracle_modes.py from 8a64bc3d.
at_slots packages-arrays platform-types 53 684 715 1612 1765 1818 1955 2012 2064 2415 2562 2740 2933 3107 3230 3247 3346 3480 3602 4251 4286 4566
at_slots owners-each01 method-owners 119 1190 2360
at_slots send-inline01 transfers 119
at_slots send-prior01 transfers 380 678 1184 2063 2573 2747 3099 3152 3610 4017 4022 4161 4545
at_slots pick-exact-now01 exact-lookup 82 1907 2235 3697 4169
at_slots pick-permits-now01 access-grants 1397
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-pick-exact-now01 \
  --runtime-java "$JAVA_HOME/bin/java" --runtime-java "$JDK21/bin/java" --runtime-java "$JDK25/bin/java" exact-lookup
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-permits-now01 \
  --runtime-java "$JAVA_HOME/bin/java" --runtime-java "$JDK21/bin/java" --runtime-java "$JDK25/bin/java" access-grants
# Use integration/ from 8acde3b0 plus TransferQueue.kt, input and diagnostics from 4fa9694a.
at_slots send-kind01 transfers 119 380 678 1184 2063 2573 3099 3152 3610 4017 4022 4545
at_slots send-kept01 transfers 2747 4161
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-send-kind01 \
  --runtime-java "$JAVA_HOME/bin/java" --runtime-java "$JDK21/bin/java" --runtime-java "$JDK25/bin/java" transfers
# Use integration/ from 8a64bc3d including guarded Stamps.kt.
at_slots stamps-safe01 stamp-methods 1423 1965 3099 3610
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-stamps-safe01 \
  --runtime-java "$JAVA_HOME/bin/java" --runtime-java "$JDK21/bin/java" --runtime-java "$JDK25/bin/java" stamp-methods
# Use the same snapshots as supply-extra23, bills-wide and actions-now01 respectively.
at_slots bridge-body01 courier-calls 1292 1469 2280 2489 2595 2958 4434
at_slots bills-slot01 bill-totals 4557
at_slots pick-flags-now01 actions 684 1397 1818 1955 3230
# Use integration/ from 4fa9694a plus AccessGrants.kt, its input, library and diagnostics from 3a4d2a6f.
at_slots card-read-now06 access-grants 242 243 657 852 1338 1397 1823 1829 1857 1973 2110 2441 2542 2727 2953 3070 3192 3256 3338 3505 3627 3633 3655 4233 4673 4725
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-card-read-now06 \
  --runtime-java "$JAVA_HOME/bin/java" --runtime-java "$JDK21/bin/java" --runtime-java "$JDK25/bin/java" access-grants
# Use the same snapshots as actions-now01, recheck-stock-levels01 and recheck-depot-routes01 respectively.
at_slots emit-actions02 actions 95 715 911 1765 2012 3480 4185 4286 4486 4663
at_slots emit-stock02 stock-levels 95 715 911 1765 2012 3480 4185 4286 4486 4663
at_slots emit-depots02 depot-routes 95 715 911 1765 2012 3480 4185 4286 4486 4663
# Use integration/ from ebb50ffa plus ArrayRoles.kt, its input and diagnostics from 4240cfdf.
at_slots enum-read-now03 array-roles 94 946 1121 1193 1426 2163 2506 2658 3279 4183
at_slots enum-kept-now03 array-roles 801 833 847 1254 1419 1545 1657 1677 1678 1809 1883 1941 2098 2173 2581 2616 2872 3232 3440 3570 3923 3990 4124
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-enum-now03 \
  --runtime-java "$JAVA_HOME/bin/java" --runtime-java "$JDK21/bin/java" --runtime-java "$JDK25/bin/java" array-roles
# Start with ea345321 and the original binary-arguments launcher.
at_slots foreign-original02 binary-arguments 95 684 715 911 1765 2012 3480 4185 4286 4486 4663
# Use integration/ from ebb50ffa with the invoice sources, input and diagnostics from 95d8a39d.
at_slots invoice-change-now02 invoice-defaults 25 73 681 758 1135 1417 1478 1500 2044 2578 2661 2984 3307 3387 3538 3864 4378 4604
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-invoice-now02 \
  --runtime-java "$JAVA_HOME/bin/java" --runtime-java "$JDK21/bin/java" --runtime-java "$JDK25/bin/java" invoice-defaults
# Start again with integration/ from ebb50ffa and only BinaryArguments.kt from 37555bb1.
at_slots foreign-guard-now02 binary-arguments 95 684 715 911 1765 2012 3480 4185 4286 4486 4663
at_slots foreign-rest-now02 binary-arguments 124 471 700 797 1633 1788 1914 2017 2037 2247 2492 2532 2554 2815 2920 3091 3193 3339 3386 3596 3822 3917 3954 3964 4152 4225 4399 4413 4744
# Use integration/ from 018a534a with BinaryArguments.kt from 37555bb1 and its diagnostic contract from 6193143a.
at_slots query-reports-now02 binary-arguments 82 95 124 471 684 715 911 1765 1907 2012 2235 2707 2899 3398 3475 3480 3936 4169 4185 4237 4286 4486 4663
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-binary-now02 \
  --runtime-java "$JAVA_HOME/bin/java" --runtime-java "$JDK21/bin/java" --runtime-java "$JDK25/bin/java" binary-arguments
# Use integration/ from 018a534a with both route-order sources and the response from b88b1642.
at_slots schema-paired-now02 route-order 31 153 210 758 918 1135 1226 1297 1500 1665 1708 1917 1954 2304 2984 3180 3307 3387 4652
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-schema-now02 \
  --runtime-java "$JAVA_HOME/bin/java" --runtime-java "$JDK21/bin/java" --runtime-java "$JDK25/bin/java" route-order
# Match emit-actions02, headers-contract, enum-read-now03 and mail-flags21 respectively.
at_slots bits-actions02 actions 380 2063 2573 4017
at_slots bits-member-contract02 member-contract 380 2063 4017
at_slots bits-array-roles02 array-roles 380 2063 4017
at_slots bits-mail-annotations02 mail-annotations 380 2063 4017
# Start again with ea345321.
at_slots bits-archived-annotations02 archived-annotations 380 2063 2573
at_slots bits-extension-annotations02 extension-annotations 380 2063 2573
# Use integration/ from b88b1642 plus ScreenLayout.kt, RouteOrder.kt and compiler_profile_inputs.py from cd99d974.
at_slots screen-roles-now02 route-order 31 153 210 217 977 1135 1271 1272 1297 1454 1500 1731 1954 2090 2216 2413 2502 2990 3180 3307 3387 3742 3804 3953 4053 4652
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-screen-mark-now02 \
  --runtime-java "$JAVA_HOME/bin/java" --runtime-java "$JDK21/bin/java" --runtime-java "$JDK25/bin/java" route-order
# Use integration/ from 5f3c0e0c plus ScreenLayout.kt, RouteOrder.kt and compiler_profile_inputs.py from c6b937aa.
at_slots form-extras-now03 route-order 31 144 153 210 977 1044 1135 1297 1500 1861 1954 2483 2502 2878 3156 3180 3258 3307 3387 3742 4652
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-form-extras-now03 \
  --runtime-java "$JAVA_HOME/bin/java" --runtime-java "$JDK21/bin/java" --runtime-java "$JDK25/bin/java" route-order
# Use integration/ from ff6667f4 plus PrivateOwner.kt, PrivateQueries.kt, compiler_profile_diagnostics.py and compiler_profile_inputs.py from 6641f75c.
at_slots tables-now03 private-table 33 191 498 550 567 609 705 1621 1713 1782 2941 3297 3738 3995 4369 4430 4700
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-tables-now03 \
  --runtime-java "$JAVA_HOME/bin/java" --runtime-java "$JDK21/bin/java" --runtime-java "$JDK25/bin/java" private-table
# Use integration/ from 9b84411b plus Defaults.kt, compiler_profile_diagnostics.py and compiler_profile_inputs.py from 3807b46f.
at_slots delivery-values-now03 defaults 76 1131 1939 3057 3382 3412 3712 4166 4294
at_slots delivery-wrap-now03 defaults 604
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-delivery-now03 \
  --runtime-java "$JAVA_HOME/bin/java" --runtime-java "$JDK21/bin/java" --runtime-java "$JDK25/bin/java" defaults
# Use the parcel-name-now23 checkout for the next two selections.
at_slots ship-methods-now04 courier-calls 130 1460 2543 2963
at_slots ship-dispatch-now04 courier-calls 672 1336
# Use chart-labels-live and menus-published respectively.
at_slots charts-batches-now04 chart-labels 410 717 2714 3418 4256 4569
at_slots registry-metadata-now04 menu-registry 125 148 223 741 921 1185 1622 1836 2176 2877 3139 3459 3515 4020 4144
# Use ea345321 for this selection.
at_slots groups-markers-now04 marker-edges 125 821 1622 3092 3139 4322
# Use integration/ from d312ae31 with PrivateQueries.kt, compiler_profile_diagnostics.py and compiler_profile_inputs.py from 06c66f9d.
at_slots routes-ambiguous-now04 private-table 33 125 191 498 550 567 609 705 1040 1621 1713 1782 2941 2997 3297 3738 3995 4369 4430 4700
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-ambiguous-xd04 \
  --runtime-java "$JAVA_HOME/bin/java" --runtime-java "$JDK21/bin/java" --runtime-java "$JDK25/bin/java" private-table
# Use integration/ from fa8728f3 with ScreenLayout.kt, RouteOrder.kt and compiler_profile_inputs.py from 9907bebc.
at_slots screen-statics-now04 route-order 31 144 153 210 977 1044 1121 1135 1297 1500 1861 1954 2163 2483 2502 2757 2878 3156 3180 3258 3307 3387 3742 4183 4497 4652
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-views-xd04 \
  --runtime-java "$JAVA_HOME/bin/java" --runtime-java "$JDK21/bin/java" --runtime-java "$JDK25/bin/java" route-order
# Use ea345321 unchanged.
at_slots orders-recheck04 static-orders 2225 3426 3907 4467
# Use invoice-change-now02 and kilograms-now23 respectively.
at_slots invoice-reader-now05 invoice-defaults 1232
at_slots parcel-entry-now05 parcel-rates 60
# Use ea345321 with mutationAdapters and verify the adapter-inclusive digest.
at_slots serialize-layout-now05 serialization 28 735 2109 3471 3671 3809 4438
# Return to the ordinary plan for subsequent trials.
# Use integration/ from b0d2a4cc with StaticOrders.kt, compiler_profile_diagnostics.py and compiler_profile_inputs.py from d6baac56.
at_slots receipt-read-now05 static-orders 60 779 1108 2225 2530 3426 3464 3470 3559 3623 3791 3798 3907 4347 4455 4467
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-receipt-xd05 \
  --runtime-java "$JAVA_HOME/bin/java" --runtime-java "$JDK21/bin/java" --runtime-java "$JDK25/bin/java" static-orders
# Start again from b0d2a4cc. Apply only the changes from d6baac56..e246e189 to CollectionViews.kt,
# compiler_profile_diagnostics.py and compiler_profile_inputs.py.
at_slots shelf-both-now05 collection-views 110 611 1153 1194 1201 1271 1441 1454 1667 1918 1947 2388 2592 2990 3037 3072 3530 3742 4268 4280 4361 4647
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-equals-xd05 \
  --runtime-java "$JAVA_HOME/bin/java" --runtime-java "$JDK21/bin/java" --runtime-java "$JDK25/bin/java" collection-views
# Use integration/ from e9bd2fa6 with PolicyReader.kt, compiler_profile_diagnostics.py and compiler_profile_inputs.py from 511f8ca2.
at_slots policy-now05 live-policy 178 321 379 428 467 699 2553 3150 3171 4001 4657
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-policy-xd05 \
  --runtime-java "$JAVA_HOME/bin/java" --runtime-java "$JDK21/bin/java" --runtime-java "$JDK25/bin/java" live-policy
# Use ea345321 unchanged.
at_slots class-size-now05 class-queries 3535
# Use integration/ from 511f8ca2 with OuterLocal.kt, compiler_oracle_modes.py,
# compiler_profile_diagnostics.py and compiler_profile_inputs.py from 3a57cc00.
at_slots outer-rows-now05 outer-local 209 503 1142 1499 1601 2323 2645 3300 4549
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-outer-xd05 \
  --runtime-java "$JAVA_HOME/bin/java" --runtime-java "$JDK21/bin/java" --runtime-java "$JDK25/bin/java" outer-local
# Use integration/ from a25fc3c7 with RouteContract.kt, compiler_profile_diagnostics.py and compiler_profile_inputs.py from 47ba26bb.
at_slots route-values-now05 route-contract 1409 1424 2322 2390 3094 3323
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-route-mirror-xd05 \
  --runtime-java "$JAVA_HOME/bin/java" --runtime-java "$JDK21/bin/java" --runtime-java "$JDK25/bin/java" route-contract
```
