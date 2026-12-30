#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
version=${1:-2.5.0}
[[ "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || exit 2
suite=${2:-all}
case "$suite" in
    all|consumer|application|histories|query-histories|provider-histories|optimizations) ;;
    *) exit 2 ;;
esac
folder=build/consumer-$version
python3 integration/sync_consumer.py "$folder"
file=$folder/app/src/main/kotlin/Added.kt
library=$folder/lib/src/main/kotlin/Extra.kt
trap 'rm -f "$file" "$library"' EXIT
run() {
    ./gradlew -p "$folder" -Pcompiler="$version" -Pkotlin.incremental=true --no-build-cache --console=plain "$@" :app:run > "$folder/output.log" 2>&1 || { cat "$folder/output.log"; exit 1; }
    grep -Fx "handlers=$expected" "$folder/output.log"
    grep -Fxq "payload=$payload" "$folder/output.log" || { cat "$folder/output.log"; exit 1; }
}
payload=null
expected=local,remote
consumer=(-p "$folder" -Pcompiler="$version" -Pfallback=false)
python3 integration/gradle_preflight.py . "${consumer[@]}"
query_histories() {
    integration/adapter-history.sh "$version"
    integration/lite-history.sh "$version"
    integration/query-history.sh "$version"
}
provider_histories() {
    integration/visibility-history.sh "$version"
    integration/constructor-history.sh "$version"
    integration/provider-history.sh "$version"
}
verify_histories() {
    query_histories
    provider_histories
}
case "$suite" in
    histories) verify_histories; exit 0 ;;
    query-histories) query_histories; exit 0 ;;
    provider-histories) provider_histories; exit 0 ;;
esac
verify_disabled_optimizations() {
    # A previous checkout must not supply the current oracles or a removed source.
    echo 'stale Full results' > "$folder/oracle.txt"
    echo 'stale Lite results' > "$folder/lite-false.txt"
    echo 'package cases; val stale = removedFunction()' > "$folder/scenarios/Removed.kt"
    integration/optimizations.sh "$version" all CONSTANT_FOLDING MEMBER_LOOKUP_FUSION DIRECT_INVOCATION QUERY_SPECIALIZATION COMPACT_METADATA SHARED_REFERENCES
}
if [[ "$suite" == optimizations ]]; then
    verify_disabled_optimizations
    exit 0
fi
./gradlew "${consumer[@]}" --no-build-cache --console=plain clean :minimal:run :minimal:closedRun :app:loaderIsolation :app:withoutReflect :app:closedRun :app:closedClasspath :app:examples > "$folder/output.log" 2>&1 || { cat "$folder/output.log"; exit 1; }
grep -F "Runtime without ClassValue OK" "$folder/output.log"
grep -F "Loader isolation OK" "$folder/output.log"
grep -F "Kotlin main OK" "$folder/output.log"
grep -F "Minimal runtime OK" "$folder/output.log" | grep -F "kotlin-stdlib-$version.jar"
grep -Fx "Static reflection OK" "$folder/output.log"
grep -Fx "Examples OK" "$folder/output.log"
grep -Fx "Application paths OK" "$folder/output.log"
grep -Fx "Package queries OK" "$folder/output.log"
grep -Fx "Linked registry OK" "$folder/output.log"
python3 integration/closed_bytecode.py "$folder/app/build/closed"
javac -proc:none -cp "$folder/app/build/closed/*" -d "$folder/build/profile-check" integration/profile/{ProviderFiles,ProviderFilesTest}.java
java -cp "$folder/build/profile-check:$folder/app/build/closed/*" perf.ProviderFilesTest
./gradlew -p "$folder" -Pcompiler="$version" -PdisabledOptimizations=all --no-build-cache --console=plain \
    :minimal:run > "$folder/minimal-disabled.log" 2>&1 || { cat "$folder/minimal-disabled.log"; exit 1; }
grep -Fq "Minimal runtime OK" "$folder/minimal-disabled.log"
run -PfullRuntime=true -PentryPoint=minimal.suspended.SuspendedKt :minimal:run :minimal:closedRun :app:loaderIsolation :regression:run :regression-consumer:run :optional:run
grep -F "Loader isolation OK" "$folder/output.log"
grep -F "Suspend main OK" "$folder/output.log"
grep -F "Full fallback OK" "$folder/output.log" | grep -F "kotlin-reflect-$version.jar"
grep -Fx "Optional dependency isolation OK" "$folder/output.log"
if ./gradlew -p "$folder" -Pcompiler="$version" -PentryPoint=minimal.Item --console=plain \
    :minimal:compileReflektBootstrap >"$folder/invalid-main.log" 2>&1; then
    echo "Missing main passed launcher validation" >&2
    exit 1
fi
grep -Fq 'minimal.Item needs a public static main' "$folder/invalid-main.log"
bash integration/closed-archives.sh "$folder" "$version"
grep -F 'Reflekt skipped optional.Unavailable' "$folder/output.log"
grep -F 'Reflekt skipped optional.requiresForeign' "$folder/output.log"
echo 'package demo; object Added : shared.Handler { override fun handle() = "added" }' > "$file"
expected=added,local,remote
run
reports=("$folder"/build/reports/kotlin-build/*.txt)
report=${reports[${#reports[@]}-1]}
grep -F 'app/src/main/kotlin/Added.kt <-' "$report"
if grep -F 'app/src/main/kotlin/Main.kt <-' "$report"; then
    echo "The unchanged query was recompiled" >&2
    exit 1
fi
echo 'package demo; object Added' > "$file"
expected=local,remote
run
echo 'package demo; object Added : shared.Handler { override fun handle() = "renamed" }' > "$file"
expected=local,remote,renamed
run
rm "$file"
expected=local,remote
run
expected=extra,local,remote
for payload in created changed; do
    cat > "$library" <<EOF
package shared
object Extra : Handler { override fun handle() = "extra" }
class Payload(val label: String = "$payload")
EOF
    run
    echo "Indexed constructor default from dependency: $payload"
done
rm "$library"
payload=null
expected=local,remote
run
changing=$folder/app/src/main/kotlin/Changing.kt
grep -Fx "annotation=initial" "$folder/output.log"
grep -Fx "markers=remote,unrelated" "$folder/output.log"
# Change only the annotation declaration in a dependency built without Reflekt.
routes=foreign/src/main/kotlin/ForeignRoutes.kt
sed '/^@Toggle$/d' "integration/$routes" > "$folder/$routes"
run
grep -Fx "markers=" "$folder/output.log"
# The class ABI stays the same when only the argument of an annotation changes.
sed 's/@Info("initial")/@Info("changed")/' integration/app/src/main/kotlin/Changing.kt > "$changing"
run
grep -Fx "annotation=changed" "$folder/output.log"
# Remove the annotation and its synthetic implementation before comparing every remaining provider.
echo 'package demo; class Changing(val initial: Int) { val extra: Int = 0 }' > "$changing"
run
grep -Fx "annotation=null" "$folder/output.log"
source integration/consumer-evidence.sh
consumer_snapshot "$folder" > "$folder/incremental.txt"
run clean
consumer_snapshot "$folder" > "$folder/clean.txt"
packages() {
    sed 's/\.[^.]*$//' "$folder/$1/build/reflekt/main/META-INF/services/io.heapy.reflekt.index.ReflektIndex" | sort -u
}
if [[ -n $(comm -12 <(packages lib) <(packages app)) ]]; then
    echo "Generated directories introduce a split package" >&2
    exit 1
fi
diff -u "$folder/clean.txt" "$folder/incremental.txt"
lookup=$folder/app/build/classes/kotlin/main/demo/LookupKt.class
javap -p -c "$lookup" > "$folder/lookup.txt"
grep -q 'indexedSingleMember:' "$folder/lookup.txt"
grep -q 'indexedSingleConstructor:' "$folder/lookup.txt"
grep -q 'indexedMemberTarget:' "$folder/lookup.txt"
grep -q 'indexedConstructorTarget:' "$folder/lookup.txt"
sed -n '/ lateLookup();/,/ alwaysFails();/p' "$folder/lookup.txt" > "$folder/late.txt"
grep -q 'indexedSingleMember:' "$folder/late.txt"
grep -q 'indexedMemberTarget:' "$folder/late.txt"
if grep -Eq 'indexedClassValue:|iterator:' "$folder/late.txt"; then
    echo "Expected fused lookup after declining direct member emission" >&2
    exit 1
fi
sed -n '/ literalMember();/,/ dynamicMember(/p' "$folder/lookup.txt" > "$folder/literal.txt"
grep -q ' literalMember();' "$folder/literal.txt"
if grep -Eq 'listOf:|iterator:|indexedSingleMember:' "$folder/literal.txt"; then
    echo "Expected a unique literal member to lower to its reference" >&2
    exit 1
fi
cp "integration/$routes" "$folder/$routes"
cp integration/app/src/main/kotlin/Changing.kt "$changing"
run
grep -Fx "markers=remote,unrelated" "$folder/output.log"
grep -Fx "annotation=initial" "$folder/output.log"
javap -c -p "$folder/app/build/classes/kotlin/main/demo/FastPathKt.class" > "$folder/static.txt"
if grep -E 'kotlin/reflect/(full/|KClass\.)|io/heapy/reflekt/Reflekt\.(createInstance|constructor)' "$folder/static.txt"; then
    echo "Expected literal reflection calls to be lowered" >&2
    exit 1
fi
# A public inline SmartReflekt query needs a JVM constructor, but consumers cannot supply a raw list factory.
echo 'package demo; fun leak() = io.heapy.reflekt.Selection { listOf(1) }' > "$file"
if ./gradlew -p "$folder" -Pcompiler="$version" :app:compileKotlin --console=plain >"$folder/selection.log" 2>&1; then
    echo "The DSL exposes its selection constructor" >&2
    exit 1
fi
grep -Fi 'cannot access' "$folder/selection.log" | grep -F 'Selection' | grep -F 'internal'
echo 'package demo; fun invalid() = io.heapy.reflekt.Reflekt.createInstance<User>()' > "$file"
if run_compile=$(./gradlew -p "$folder" -Pcompiler="$version" :app:compileKotlin --console=plain 2>&1); then
    echo "A constructor with mandatory parameters compiled unexpectedly" >&2
    exit 1
fi
grep -Fq "Reflekt requires one public constructor with no required parameters for User" <<< "$run_compile" || { echo "$run_compile"; exit 1; }
echo "Required-argument diagnostic OK"
rm "$file"
run -Prewrite=false
javap -c -p "$folder/app/build/classes/kotlin/main/demo/FastPathKt.class" > "$folder/dynamic.txt"
grep -q 'kotlin/reflect/full/' "$folder/dynamic.txt"
integration/mixed.sh "$version"
integration/portable-history.sh "$version"
integration/index-compatibility.sh "$version"
integration/dependency-update.sh "$version"
integration/binary-members.sh "$version"
integration/annotation-replacement.sh "$version"
if [[ "$suite" != application ]]; then verify_histories; fi
integration/modes.sh "$version"
verify_runtime_compatibility "$folder" "$version"
if [[ "$suite" == all ]]; then verify_disabled_optimizations; fi
