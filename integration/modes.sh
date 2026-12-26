#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
version=${1:-2.5.0}
[[ "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || exit 2
folder=build/consumer-$version
mkdir -p "$folder"
tar -C integration --exclude=build --exclude=.gradle --exclude=.kotlin -cf - . | tar -C "$folder" -xf -
file=$folder/scenarios/Unsupported.kt
trap 'rm -f "$file"' EXIT
cat > "$file" <<'KOTLIN'
package cases

import kotlin.reflect.jvm.javaMethod
fun forbidden() = Root::toString.javaMethod
fun direct() = Root::class.isFinal
KOTLIN
python3 integration/generate.py "$folder"
compile() {
    ./gradlew -p "$folder" -Pcompiler="$version" -Ppolicy="$1" --console=plain --info :probe:compileKotlin >"$folder/$1.log" 2>&1
}
compile REPORT || { tail -60 "$folder/REPORT.log"; exit 1; }
grep -F 'Reflekt compilation report:' "$folder/REPORT.log"
grep -E 'Unsupported.kt.*Reflekt REPORT: javaMethod' "$folder/REPORT.log"
if compile STRICT; then echo "STRICT unexpectedly accepted javaMethod"; exit 1; fi
grep -E 'Unsupported.kt.*Reflekt STRICT: javaMethod' "$folder/STRICT.log"
# A literal class flag folds directly. A dynamic function flag in the differential suite uses the index.
if grep -Eq 'Unsupported\.kt.*Reflekt STRICT: isFinal' "$folder/STRICT.log"; then exit 1; fi
grep -E 'Scenarios\.kt.*Reflekt STRICT: isFinal \(indexed operation' "$folder/STRICT.log"
