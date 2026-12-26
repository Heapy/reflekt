#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
version=${1:-2.5.0}
[[ "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || exit 2
folder=build/consumer-$version
# Compare against unmodified libraries in separate programs, even when a pass is disabled.
if [[ ! -s "$folder/oracle.txt" ]]; then integration/compare.sh "$version"; fi
if [[ ! -s "$folder/lite-false.txt" ]]; then integration/lite.sh "$version"; fi
tar -C integration --exclude=build --exclude=.gradle --exclude=.kotlin -cf - . | tar -C "$folder" -xf -
python3 integration/generate.py "$folder"
if [[ $# -lt 2 ]]; then set -- "$version" all; fi
for pass in "${@:2}"; do
    log="$folder/no-$pass.log"
    ./gradlew -p "$folder" -Pcompiler="$version" -PdisabledOptimizations="$pass" -Pfallback=false \
        --console=plain :probe:run :lite:run :app:withoutReflect > "$log" 2>&1 || { tail -80 "$log"; exit 1; }
    diff -u "$folder/oracle.txt" <(grep '^case ' "$log")
    diff -u "$folder/lite-false.txt" <(grep '^lite ' "$log")
    grep -Fxq 'enum entries [LIGHT, DARK]' "$log"
    grep -Fxq 'Static reflection OK' "$log"
    javap -p -c "$folder/app/build/classes/kotlin/main/demo/LookupKt.class" > "$folder/no-$pass.txt"
    case "$pass" in
        all|MEMBER_LOOKUP_FUSION)
            if grep -Eq 'indexed(SingleMember|SingleConstructor|MemberTarget|ConstructorTarget):' "$folder/no-$pass.txt"; then
                echo 'Unexpected fused lookup' >&2
                exit 1
            fi ;;
        DIRECT_INVOCATION)
            grep -q 'indexedSingleMember:' "$folder/no-$pass.txt"
            if grep -Eq 'indexed(MemberTarget|ConstructorTarget):' "$folder/no-$pass.txt"; then exit 1; fi ;;
    esac
    echo "Full and Lite agree without $pass on $version"
done
