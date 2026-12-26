#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
version=${1:-2.5.0}
[[ "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || exit 2
folder=build/consumer-$version
mkdir -p "$folder"
tar -C integration --exclude=build --exclude=.gradle --exclude=.kotlin -cf - . | tar -C "$folder" -xf -
file=$folder/scenarios/Unsupported.kt
overload=$folder/scenarios/Unrelated.kt
trap 'rm -f "$file" "$overload"' EXIT
# An unrelated extension with the same package and name must not be sent to a Lite helper.
cat > "$overload" <<'KOTLIN'
package kotlinx.reflect.lite.jvm

val String.kotlinFunction: String get() = this
fun keepUnrelated(value: String) = value.kotlinFunction
KOTLIN
cat > "$file" <<'KOTLIN'
package cases

import kotlin.reflect.jvm.javaMethod
fun forbidden() = Root::toString.javaMethod
fun direct() = Root::class.isFinal
fun escaped(types: List<kotlin.reflect.KClass<*>>) = types.filter(kotlin.reflect.KClass<*>::isData)
KOTLIN
python3 integration/generate.py "$folder"
compile() {
    ./gradlew -p "$folder" -Pcompiler="$version" -Ppolicy="$1" --console=plain --info :probe:compileKotlin >"$folder/$1.log" 2>&1
}
compile REPORT || { tail -60 "$folder/REPORT.log"; exit 1; }
grep -E 'Reflekt compilation report: .*constants=[1-9][0-9]* .*unsupported=2 ' "$folder/REPORT.log"
grep -E 'Unrelated.kt.*Reflekt REPORT: kotlinFunction .*unsupported operation' "$folder/REPORT.log"
javap -c -p "$folder/probe/build/classes/kotlin/main/kotlinx/reflect/lite/jvm/UnrelatedKt.class" |
    grep 'getKotlinFunction:'
grep -E 'Unsupported.kt.*Reflekt REPORT: javaMethod' "$folder/REPORT.log"
grep -E 'Unsupported.kt.*Reflekt REPORT: isData ' "$folder/REPORT.log"
if compile STRICT; then echo "STRICT unexpectedly accepted javaMethod"; exit 1; fi
grep -E 'Unrelated.kt.*Reflekt STRICT: kotlinFunction .*unsupported operation' "$folder/STRICT.log"
grep -E 'Unsupported.kt.*Reflekt STRICT: javaMethod' "$folder/STRICT.log"
grep -E 'Unsupported.kt.*Reflekt STRICT: isData ' "$folder/STRICT.log"
# A literal class flag folds directly. A dynamic function flag in the differential suite uses the index.
if grep -Eq 'Unsupported\.kt.*Reflekt STRICT: isFinal' "$folder/STRICT.log"; then exit 1; fi
grep -E 'Scenarios\.kt.*Reflekt STRICT: isFinal \(indexed operation' "$folder/STRICT.log"
