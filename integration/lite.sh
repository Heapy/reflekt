#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
version=${1:-2.5.0}
[[ "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || exit 2
folder=build/consumer-$version
mkdir -p "$folder"
tar -C integration --exclude=build --exclude=.gradle --exclude=.kotlin -cf - . | tar -C "$folder" -xf -
for rewrite in false true; do
    log=$folder/lite-$rewrite.log
    ./gradlew -p "$folder" -Pcompiler="$version" -Prewrite="$rewrite" --console=plain :lite:run >"$log" 2>&1 || { cat "$log"; exit 1; }
    grep '^lite ' "$log" > "$folder/lite-$rewrite.txt"
    javap -p -c "$folder/lite/build/classes/kotlin/main/lite/ExampleKt.class" > "$folder/lite-$rewrite.bytecode"
done
diff -u "$folder/lite-false.txt" "$folder/lite-true.txt"
grep -q 'getLiteKClass' "$folder/lite-false.bytecode"
grep -A3 'boolean literal()' "$folder/lite-true.bytecode" | grep -q 'iconst_1'
for entry in liteClass liteSingleMember liteCallSuspend litePackage liteFunctionFromMethod liteFunctionFromConstructor litePropertyFromField; do
    grep -q "io/heapy/reflekt/.*$entry:" "$folder/lite-true.bytecode"
done
if grep -E 'kotlinx/reflect/lite/(jvm/JvmClassMappingKt|jvm/ReflectJvmMapping|full/KClasses|full/KCallables)' "$folder/lite-true.bytecode"; then exit 1; fi
echo "Lite bridge OK on $version"
