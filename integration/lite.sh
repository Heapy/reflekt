#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
version=${1:-2.5.0}
[[ "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || exit 2
folder=build/consumer-$version
python3 integration/sync_consumer.py "$folder"
lite_tasks=(:lite:run)
if [[ -n ${REFLEKT_CONVERSION_JAVA:-} ]]; then lite_tasks+=(:lite:installDist); fi
compare_lite_jvm() {
    [[ -n ${REFLEKT_CONVERSION_JAVA:-} ]] || return 0
    local name="$1" indexed="$2" log="$folder/lite-jvm-$1"
    "$REFLEKT_CONVERSION_JAVA" -DexpectIndexed="$indexed" -cp "$folder/lite/build/install/lite/lib/*" \
        lite.ExampleKt > "$log.log"
    grep '^lite ' "$log.log" > "$log.txt"
    if [[ $name == false ]]; then
        test "$(grep -c '^lite errors[.]' "$log.txt")" -eq 159
        grep -Fxq 'lite errors.constructorWrongBy java.lang.IllegalArgumentException/java.lang.ClassCastException 0' "$log.txt"
        grep -Fxq 'lite errors.setterNullBy java.lang.IllegalArgumentException/java.lang.NullPointerException 0' "$log.txt"
    else
        diff -u "$folder/lite-jvm-false.txt" "$log.txt"
    fi
}
for rewrite in false true; do
    log=$folder/lite-$rewrite.log
    options=(--console=plain)
    if [[ $rewrite == true ]]; then options+=(-PtraceDecisions --info --no-build-cache); fi
    ./gradlew -p "$folder" -Pcompiler="$version" -Prewrite="$rewrite" "${options[@]}" "${lite_tasks[@]}" >"$log" 2>&1 || { cat "$log"; exit 1; }
    compare_lite_jvm "$rewrite" "$rewrite"
    grep '^lite ' "$log" > "$folder/lite-$rewrite.txt"
    python3 integration/check_number_bounds.py lite "$folder/lite-$rewrite.txt"
    grep -Fxq 'lite return types [T, T, true, null, null, 1]' "$folder/lite-$rewrite.txt"
    grep -Fxq 'lite constructor parameter ownership OK' "$folder/lite-$rewrite.txt"
    test "$(grep -c '^lite target-error ' "$folder/lite-$rewrite.txt")" -eq 6
    test "$(grep -c '^lite .*modality ' "$folder/lite-$rewrite.txt")" -eq 2
    test "$(grep -c '^lite direct-access ' "$folder/lite-$rewrite.txt")" -eq 7
    grep -Fxq 'lite protected-ctor [12, 38, denied, denied, false] [45, 45] [denied, 45] 5' "$log"
    test "$(grep -Ec '^lite checked-identity [a-z]+ \[true, true, true, 2, 1\]$' "$folder/lite-$rewrite.txt")" -eq 7
    grep -Fxq 'lite value arguments OK' "$log"
    grep -Fxq 'lite suspend results OK' "$log"
    grep -Fxq 'lite accessor grants OK' "$folder/lite-$rewrite.txt"
    test "$(grep -c '^lite jvmSetter ' "$folder/lite-$rewrite.txt")" -eq 5
    test "$(grep -c '^lite errors[.]' "$folder/lite-$rewrite.txt")" -eq 159
    test "$(grep -c '^lite context ' "$folder/lite-$rewrite.txt")" -eq 4
    test "$(grep -c '^lite argument-reads ' "$folder/lite-$rewrite.txt")" -eq 12
    test "$(grep -c '^lite direct-parents ' "$folder/lite-$rewrite.txt")" -eq 8
    grep -Fxq 'lite direct-parents SingleMarker [FirstMarker]' "$folder/lite-$rewrite.txt"
    grep -Fxq 'lite direct-parents ExplicitLast [FirstMarker, Any]' "$folder/lite-$rewrite.txt"
    grep -Fxq 'lite direct-parents ExplicitFirst [Any, FirstMarker]' "$folder/lite-$rewrite.txt"
    test "$(grep -c '^lite suspended-accessor ' "$folder/lite-$rewrite.txt")" -eq 2
    test "$(grep -c '^lite context-property ' "$folder/lite-$rewrite.txt")" -eq 8
    test "$(grep -c '^lite context-access ' "$folder/lite-$rewrite.txt")" -eq 2
    view='111, true, kotlin.Unit'
    if [[ $rewrite == true ]]; then view='000, IllegalAccessException, IllegalAccessException'; fi
    for name in secret privateExtension; do
        grep -Fxq "lite-access independent $name [$view]" "$log"
    done
    test "$(grep -c '^lite errors[.]access[012][.]' "$folder/lite-$rewrite.txt")" -eq 88
    grep -Fxq 'lite JVM mappings OK' "$folder/lite-$rewrite.txt"
    javap -p -c "$folder/lite/build/classes/kotlin/main/lite/"{ExampleKt,ValueArgumentsKt,HandleSemanticsKt,MethodFixtureKt,ReturnTypesKt,ContextsKt,ContextPropertiesKt,ContextAccessKt,JvmTypesKt,InvocationErrorsKt,DirectAccessKt}.class > "$folder/lite-$rewrite.bytecode"
done
diff -u "$folder/lite-false.txt" "$folder/lite-true.txt"
grep -F 'Lite classpath' "$folder/lite-true.log" | grep -F 'reflekt-lite-' |
    grep -F "kotlin-stdlib-$version.jar" | grep -F "kotlin-metadata-jvm-$version.jar"
disabled=$folder/lite-disabled.log
./gradlew -p "$folder" -Pcompiler="$version" -PtraceDecisions -PdisabledOptimizations=all --console=plain --info \
    --no-build-cache :lite:compileKotlin --rerun "${lite_tasks[@]}" >"$disabled" 2>&1 || { tail -60 "$disabled"; exit 1; }
compare_lite_jvm disabled true
grep '^lite ' "$disabled" > "$folder/lite-disabled.txt"
diff -u "$folder/lite-true.txt" "$folder/lite-disabled.txt"
python3 integration/decision_trace.py "$folder/lite-true.log" --disabled "$disabled" --lite
javap -p -c "$folder/lite/build/classes/kotlin/main/lite/ExampleKt.class" > "$folder/lite-disabled.bytecode"
python3 integration/benchmark_passes.py --verify-lite "$folder"
strict=$folder/lite-strict.log
if ./gradlew -p "$folder" -Pcompiler="$version" -Ppolicy=STRICT --console=plain --info --no-build-cache \
    :lite:compileKotlin --rerun >"$strict" 2>&1; then
    echo "STRICT unexpectedly accepted the Lite fallback sites" >&2
    exit 1
fi
grep -Fxq '> Task :lite:compileKotlin FAILED' "$strict"
python3 integration/mode_diagnostics.py "$folder/lite-true.log" --strict "$strict"
native=$folder/lite-native.log
./gradlew -p "$folder" -Pcompiler="$version" -PnativeLite=true --console=plain --info --no-build-cache "${lite_tasks[@]}" >"$native" 2>&1 ||
    { cat "$native"; exit 1; }
compare_lite_jvm native false
# Each reference and its equivalent lambda must retain its own diagnostic on both K2 versions.
test "$(grep -c 'ReferenceRoutes[.]kt:.*Reflekt decision ' "$folder/lite-true.log")" -eq 6
test "$(grep -c 'ReferenceRoutes[.]kt:.*Reflekt REPORT:' "$native")" -eq 6
for site in name:6:50 name:7:56 isData:8:49 isData:9:52 parameters:10:49 parameters:11:55; do
    property=${site%%:*}
    position=${site#*:}
    test "$(grep -c "ReferenceRoutes[.]kt:$position Reflekt decision .*|GET|$property|.* Indexed risk=true$" "$folder/lite-true.log")" -eq 1
    test "$(grep -c "ReferenceRoutes[.]kt:$position Reflekt REPORT: $property (Lite adapter is absent" "$native")" -eq 1
done
diff -u "$folder/lite-false.txt" <(grep '^lite ' "$native")
javap -p -c "$folder/lite/build/classes/kotlin/main/lite/ExampleKt.class" > "$folder/lite-native.bytecode"
grep -Fq 'Lite adapter is absent. Enable reflekt { lite.set(true) }' "$native"
grep -q 'getLiteKClass' "$folder/lite-native.bytecode"
if grep -q 'io/heapy/reflekt/lite/Lite' "$folder/lite-native.bytecode"; then exit 1; fi
grep -q '^Lite classpath ' "$native"
if grep -q '^Lite classpath .*reflekt-lite-' "$native"; then exit 1; fi
grep -q 'getLiteKClass' "$folder/lite-false.bytecode"
grep -A3 'boolean literal()' "$folder/lite-true.bytecode" | grep 'iconst_1' >/dev/null
for entry in liteClass liteSingleMember liteCallSuspend litePackage liteFunctionFromMethod liteFunctionFromConstructor litePropertyFromField; do
    grep -q "io/heapy/reflekt/.*$entry:" "$folder/lite-true.bytecode"
done
if grep -E 'kotlinx/reflect/lite/(jvm/JvmClassMappingKt|jvm/ReflectJvmMapping|full/KClasses|full/KCallables)' "$folder/lite-true.bytecode"; then exit 1; fi
echo "Lite bridge OK on $version"
