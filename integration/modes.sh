#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
version=${1:-2.5.0}
[[ "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || exit 2
folder=build/consumer-$version
python3 integration/sync_consumer.py "$folder"
file=$folder/scenarios/Unsupported.kt
overload=$folder/scenarios/Unrelated.kt
trap 'rm -f "$file" "$overload"' EXIT
# An unrelated extension with the same package and name must not be sent to a Lite helper.
cat > "$overload" <<'KOTLIN'
package kotlinx.reflect.lite.jvm

val String.kotlinFunction: String get() = this
fun keepUnrelated(value: String) = value.kotlinFunction
fun String.`foreign | 20% `(): String = this
fun keepForeign(value: String) = value.`foreign | 20% `()
KOTLIN
cat > "$file" <<'KOTLIN'
package cases

import kotlin.reflect.jvm.javaMethod
import kotlin.reflect.full.cast
import kotlin.reflect.full.contextParameters
@OptIn(ExperimentalContextParameters::class)
fun contexts(callable: kotlin.reflect.KCallable<*>) = callable.contextParameters
fun forbidden() = Root::toString.javaMethod
fun direct() = Root::class.isFinal
class Local
fun castLiteral(value: Any?) = Local::class.cast(value)
fun fusedLiteral() = Local::class.members.single { it.name == "toString" }
fun fusedDynamic(type: kotlin.reflect.KClass<*>) = type.members.single { "toString" == it.name }
fun escaped(types: List<kotlin.reflect.KClass<*>>) = types.filter(kotlin.reflect.KClass<*>::isData)
fun escapedCall() = kotlin.reflect.KCallable<*>::call
KOTLIN
python3 integration/generate.py "$folder" "$version"
compile() {
    local policy=$1 log=$2
    shift 2
    ./gradlew -p "$folder" -Pcompiler="$version" -Ppolicy="$policy" "$@" -PtraceDecisions --no-build-cache --console=plain --info \
        :probe:compileKotlin --rerun >"$folder/$log.log" 2>&1
}
compile REPORT disabled -PdisabledOptimizations=all || { tail -60 "$folder/disabled.log"; exit 1; }
compile REPORT REPORT || { tail -60 "$folder/REPORT.log"; exit 1; }
python3 integration/decision_trace.py "$folder/REPORT.log" --disabled "$folder/disabled.log"
grep -E 'Reflekt compilation report: .*constants=[1-9][0-9]* .*unsupported=3 ' "$folder/REPORT.log"
grep -F 'Reflekt REPORT: foreign | 20%  (unsupported operation' "$folder/REPORT.log"
grep -E 'Unrelated.kt.*Reflekt REPORT: kotlinFunction .*unsupported operation' "$folder/REPORT.log"
javap -c -p "$folder/probe/build/classes/kotlin/main/kotlinx/reflect/lite/jvm/UnrelatedKt.class" |
    grep 'getKotlinFunction:'
grep -E 'Unsupported.kt.*Reflekt REPORT: javaMethod' "$folder/REPORT.log"
# K2.4 exposes a symbol-only reference. K2.5 gives the plugin an editable body.
javap -c -p "$folder/probe/build/classes/kotlin/main/cases/UnsupportedKt"*.class > "$folder/reference.txt"
grep -q 'kotlin/reflect/KCallable.call:' "$folder/reference.txt"
grep -Fq 'checkedCast:' "$folder/reference.txt"
grep -Fq 'indexedContextParameters:' "$folder/reference.txt"
if grep -q 'kotlin/reflect/full/KCallables.getContextParameters' "$folder/reference.txt"; then exit 1; fi
case "$version" in
    2.4.21)
        reason='callable reference has no body to rewrite'
        grep -q 'kotlin/reflect/KClass.isData:' "$folder/reference.txt"
        if grep -Eq 'indexed(ClassFlag|Callable):' "$folder/reference.txt"; then exit 1; fi ;;
    2.5.0)
        reason='indexed operation may require JVM fallback'
        grep -q 'indexedClassFlag:' "$folder/reference.txt"
        grep -q 'indexedCallable:' "$folder/reference.txt"
        if grep -q 'kotlin/reflect/KClass.isData:' "$folder/reference.txt"; then exit 1; fi ;;
    *)
        echo "No callable-reference expectations for Kotlin $version" >&2
        exit 1 ;;
esac
if compile STRICT STRICT; then echo "STRICT unexpectedly accepted javaMethod"; exit 1; fi
python3 integration/mode_diagnostics.py "$folder"
grep -E 'Unrelated.kt.*Reflekt STRICT: kotlinFunction .*unsupported operation' "$folder/STRICT.log"
grep -E 'Unsupported.kt.*Reflekt STRICT: javaMethod' "$folder/STRICT.log"
for policy in REPORT STRICT; do
    test "$(grep -Ec "Unsupported.kt.*Reflekt $policy: contextParameters \(indexed operation may require JVM fallback\)" "$folder/$policy.log")" -eq 1
    for name in isData call; do
        count=$(grep -Ec "Unsupported.kt.*Reflekt $policy: $name " "$folder/$policy.log" || true)
        [[ $count == 1 ]] || { echo "Expected one $policy diagnostic for $name, got $count" >&2; exit 1; }
        grep -E "Unsupported\.kt.*Reflekt $policy: $name \($reason\)" "$folder/$policy.log"
    done
done
if grep -q 'Reflekt decision ' "$folder/STRICT.log"; then exit 1; fi
# A literal class flag folds directly. A dynamic function flag in the differential suite uses the index.
if grep -Eq 'Unsupported\.kt.*Reflekt STRICT: isFinal' "$folder/STRICT.log"; then exit 1; fi
grep -E 'Scenarios\.kt.*Reflekt STRICT: isFinal \(indexed operation' "$folder/STRICT.log"
