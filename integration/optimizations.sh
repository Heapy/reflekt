#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
version=${1:-2.5.0}
[[ "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || exit 2
folder=build/consumer-$version
# Each invocation needs fresh oracles compiled from these exact sources, even on a reused checkout.
integration/lite.sh "$version"
integration/compare.sh "$version"
cp "$folder/api-benchmarks/src/passes/kotlin/perf/Literals.kt" "$folder/app/src/main/kotlin/Literals.kt"
if [[ $# -lt 2 ]]; then set -- "$version" all; fi
for pass in "${@:2}"; do
    log="$folder/no-$pass.log"
    ./gradlew -p "$folder" -Pcompiler="$version" -PdisabledOptimizations="$pass" -Pfallback=false \
        --console=plain :probe:run :probe:runWithFull :probe:installDist :lite:run :app:withoutReflect > "$log" 2>&1 ||
        { tail -80 "$log"; exit 1; }
    if [[ -n ${REFLEKT_CONVERSION_JAVA:-} ]]; then
        "$REFLEKT_CONVERSION_JAVA" -cp "$folder/probe/build/install/probe/lib/*" \
            cases.staticinit.ConversionFailuresKt > "$folder/conversions-$pass.txt"
        diff -u "$folder/conversions-oracle.txt" "$folder/conversions-$pass.txt"
    fi
    diff -u <(grep '^lite-access ' "$folder/lite-true.log") <(grep '^lite-access ' "$log")
    diff -u "$folder/lite-false.txt" <(grep '^lite ' "$log")
    grep -Fxq 'Static reflection OK' "$log"
    classes=$folder/app/build/classes/kotlin/main
    javap -p -c "$classes/demo/LookupKt.class" "$classes/perf/LiteralsKt.class" "$classes/demo/FastPathKt.class" \
        "$folder/probe/build/classes/kotlin/main/cases/DirectConstructionKt.class" > "$folder/no-$pass.txt"
    javap -p -c "$folder/lite/build/classes/kotlin/main/lite/ExampleKt.class" > "$folder/no-$pass-lite.bytecode"
    bash integration/checked-body.sh "$folder" "$pass"
    python3 integration/benchmark_passes.py --verify-consumer "$folder" "$pass"
    echo "Full and Lite agree without $pass on $version"
done
