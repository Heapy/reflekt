#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
version=${1:-2.5.0}
[[ "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || exit 2
folder=build/consumer-$version
python3 integration/sync_consumer.py "$folder"
python3 integration/generate.py "$folder"
for module in oracle probe; do
    ./gradlew -p "$folder" -Pcompiler="$version" --console=plain ":$module:run" > "$folder/$module.log" 2>&1 ||
        { cat "$folder/$module.log"; exit 1; }
    grep '^case ' "$folder/$module.log" > "$folder/$module.txt"
done
test "$(grep -c '^case jvm' "$folder/oracle.txt")" -eq 11
test "$(grep -c '^case Sample' "$folder/oracle.txt")" -eq 24
test "$(grep -c '^case shape' "$folder/oracle.txt")" -eq 23
grep -Fxq 'enum entries [LIGHT, DARK]' "$folder/probe.log"
grep -Fxq 'suspend masks [7, 7, 7, 7]' "$folder/probe.log"
grep -Fxq 'revoked defaults [IllegalAccessException, IllegalAccessException, []]' "$folder/probe.log"
grep -Fxq 'revoked defaults [IllegalArgumentException, 9, [default, method]]' "$folder/oracle.log"
error=KotlinReflectionInternalError
grep -Fxq "suspend masks [$error, $error, $error, $error]" "$folder/oracle.log"
if [[ $version == 2.4.21 ]]; then
    grep -Fxq 'enum entries ArrayIndexOutOfBoundsException' "$folder/oracle.log"
else
    grep -Fxq 'enum entries [LIGHT, DARK]' "$folder/oracle.log"
fi
diff -u "$folder/oracle.txt" "$folder/probe.txt"
grep -q '^case simpleFacts ' "$folder/oracle.txt"
grep -q '^case simpleHandles ' "$folder/oracle.txt"
test "$(grep -c '^case errors[.]' "$folder/oracle.txt")" -eq 483
test "$(grep -c '^case errors[.]access[012][.]' "$folder/oracle.txt")" -eq 94
test "$(grep -c '^case access ' "$folder/oracle.txt")" -eq 6
grep -q '^case evaluation ' "$folder/oracle.txt"
grep -q '^case boundKeys ' "$folder/oracle.txt"
grep -q '^case boundCalls ' "$folder/oracle.txt"
grep -q '^case boundNull ' "$folder/oracle.txt"
test "$(grep -c '^case container ' "$folder/oracle.txt")" -eq 2
test "$(grep -Ec '^case mutable [a-z-]+ (true|false)$' "$folder/oracle.txt")" -eq 72
grep -q '^case annotationSites ' "$folder/oracle.txt"
grep -Fxq 'case createInstance [[InvocationTargetException, IllegalStateException], [InvocationTargetException, IllegalArgumentException], value, [default, body, value]]' "$folder/oracle.txt"
javap -c -p "$folder/probe/build/classes/kotlin/main/cases/"{ScenariosKt,TypeShapesKt,ContractsKt,BoundParametersKt,AccessorHandlesKt,AccessorAnnotationsKt,DirectConstructionKt,ContainersKt,MutableCollectionsKt,JvmTypesKt,InvocationErrorsKt}.class > "$folder/probe-bytecode.txt"
if grep -E 'kotlin/reflect/(full/|jvm/)|java/lang/reflect/|Class.forName' "$folder/probe-bytecode.txt"; then
    echo "Unexpected reflection in generated program" >&2
    exit 1
fi
providers=("$folder"/probe/build/classes/kotlin/main/cases/ReflektIndex_*.class)
test -f "${providers[0]}" || { echo 'Missing generated providers' >&2; exit 1; }
if grep -aFl "access\$clone" "${providers[@]}"; then
    echo "The JDK cannot host generated accessors for Enum.clone" >&2
    exit 1
fi
grep -aFl 'items(Ljava/lang/Object;)Ljava/util/List;' "${providers[@]}" | grep -vF '$' > /dev/null || {
    echo 'Missing shared reference for an unbounded parameter returning a Kotlin List' >&2
    exit 1
}
echo "Differential tests passed on $version"
