# Reproduce paired compiler pilots

Use the [frozen evidence](../../docs/compiler-mutation-progress.md#reproduce) for `$frozen/gaps.json`. Set `branch` to the absolute path of this checkout. Run these Bash examples in clean checkouts of the revisions shown. Keep the independent bundle IDs and raw results for [comparison](alternatives.md#compare-targeted-pilots).

## Historical controls

Use the `1777b518` checkout, its original compiler bundle and Linux x64 Temurin 17.0.21.1+2. Keep the unmodified checkout at `$frozen` for replay. Set `$work` to a new absolute directory and reuse `archive`, `compiler`, `branch` and `pins` from the progress document. Restore classpaths from the independently pinned compiler bundle. Include `lite` in each targeted pack to retain the original adapter classpath. Check which program actually ran in the resulting ledger.

```bash
set -e
mkdir "$work"
git -C "$branch" archive 1777b518 | tar -xf - -C "$work"
cd "$work"
git -C "$branch" archive ce59f156 integration/compiler_oracles integration/binary-members \
  'integration/compiler_profile*.py' integration/compiler_audit.py integration/compiler_oracle_modes.py | tar -xf -
PYTHONPATH=integration python3 - "$compiler" <<'PY'
import json, pathlib, sys
from compiler_shards import restore
root = pathlib.Path(sys.argv[1])
plan, _, _, paths = restore(root, "80bf74bea75d412bd5f6ec65d693955e682223aeb657461a2acba9e8aad12039")
for group in ("inputs", "adapters"):
    config = {v: {name: cp for name, cp in row.items()
                  if (name in {"compiler", "dsl", "full", "runtime"}) == (group == "inputs")}
              for v, row in paths.items()}
    pathlib.Path(group + ".json").write_text(json.dumps(config))
PY
after=()
original_pilot() {
  local profile=$1 out=$work/$1 id results summary
  shift
  local cmd=(python3 integration/compiler_profile_shards.py --bundle "$out-control")
  id=$("${cmd[@]}" pack --fresh --jar "$compiler/compiler.jar" --inputs inputs.json --adapters adapters.json \
       --profiles "$profile" lite --shards 1 --hybrid 1 --pilot-sites "$@")
  "${cmd[@]}" run --id "$id" --out "$out" --shard 0
  "${cmd[@]}" merge --id "$id" --out "$out"
  results=$(sha256sum "$out/profile-results.json" | cut -d' ' -f1)
  summary=$(sha256sum "$out/summary.json" | cut -d' ' -f1)
  after+=( --after "$work" "$out" "$id" "$results" "$summary" )
}
dsl=( 1693cf40fb6a4cdf39fb59a4 1ab3db53f7cd8cd722636c31 33c7082c93b556c6d46cf81d 51c8604571fc1157a4bc67b1
      6fe421ec668abcf5d4c5cd55 ac3b5b331c16bdebafe2008c ca0a92da7b821f8b29a028fd cda7c5199fc07af46c6ec921
      f1bd26a752e62dd674b5c168 )
fallback=( 04b846a01481c3658a5c03bc 0f641f749103aebcd7415ac3 2bb7da576313c90f1ad69717 2e7c6b5b8dfccfd5385e54f0
           304747bf5fb6ed99954ac612 3794f1ddbda47832cc2c959d 3bad475f891e6ac2f6a86c34 3f3f2bd9803b552709051f67
           4480a731002db3cd4c291048 5dbd7bd99f6496d7d6acca1e a775de208808e9af50415503 ab99688ad4fb70948ba2613c
           c026c5017f4de231f433442c df30277c3321bc63522430da e535addc843d8e9de5c5ee3f ecf35705b9c61bb20e55c8e6 )
original_pilot command-factory "${dsl[@]}"
original_pilot compatibility "${fallback[@]}"
python3 -I -B "$branch/integration/compiler_pilot_deltas.py" --plan-id "${pins[5]}" \
  --campaign "$frozen" "$archive" "${pins[3]}" "${pins[7]}" "${pins[9]}" "${after[@]}" --out deltas.json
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

For the refreshed pilots, start with a clean `dd535102` checkout and reuse the `pilot` function above. Rebuild the compiler and inputs there. Run the history baseline before overlaying the fixture changes from this branch. Verify the plan ID before combining results.

```bash
pilot history-before java-history 532ef5ee3f7d1ab155fcd4f1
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
arrays=( 73f71d41f11ed8d755d7e066 a6582cd0af6a0feb91ee5766 6968d79abcf340f8ec83b883 0b8775fb40399331c564f536
         0521eacd3d2522b04aedbb02 4fb1bf500d7683f6f2b7d19f 38588f19e852dbcaa932de7a a2ac70e2712f3a094e69a93f )
labels=( 3a95bc8beab0335df5c7cf75 603f28d0111c494bcecafa9c )
pilot ann-before array-roles "${arrays[@]}"
pilot ann-labels-before class-queries "${labels[@]}"
pilot keys-after annotation-keys "${arrays[@]}" "${labels[@]}"
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/modes-keys annotation-keys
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
