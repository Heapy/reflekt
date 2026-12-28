#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
version=${1:-2.5.0}
[[ "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || exit 2
folder=integration/mixed
log=build/consumer-$version/joint-strict.log
mkdir -p "$(dirname "$log")"
build() {
    ./gradlew -p "$folder" -Pcompiler="$version" --console=plain "$@"
}
# Keep the JVM-only test publication separate from complete multiplatform metadata.
./gradlew -p portable -Pcompiler="$version" --console=plain :catalog:publishJvmPublicationToMixedRepository
build clean :plain:run :multi:jvmJar :multi:jvmTest :provider:run
jar=("$folder"/multi/build/libs/*.jar)
mapped=$(javap -c -p "$folder/multi/build/classes/kotlin/jvm/test/mixed/CombinedTest.class")
test "$(grep -c 'CatalogKt.generatedSelection:' <<<"$mapped")" -eq 4
test "$(grep -c 'Catalog.subtypesOf:' <<<"$mapped")" -eq 2
service=META-INF/services/io.heapy.reflekt.index.ReflektIndex
unzip -p "${jar[0]}" "$service" | grep -F 'ReflektDirectory_'
code=$(javap -c -p -classpath "${jar[0]}" mixed.PlatformKt)
grep -F 'indexedClassValue:' <<<"$code"
if grep -F 'kotlin/reflect/full/' <<<"$code"; then exit 1; fi
build :multi:closedRun
bootstrap=$(javap -c -p -classpath "$folder/multi/build/classes/reflekt/bootstrap" ReflektBootstrap)
grep -F 'ReflektDirectory_' <<<"$bootstrap"
grep -F 'installReflektIndex' <<<"$bootstrap"
invalid=build/consumer-$version/joint-invalid-main.log
if build -PentryPoint=mixed.Platform :multi:compileReflektBootstrap >"$invalid" 2>&1; then
    echo "Missing main passed Multiplatform launcher validation" >&2
    exit 1
fi
grep -F 'mixed.Platform needs a public static main' "$invalid"
roots=build/consumer-$version/joint-invalid-roots.log
if build -PinvalidRoots :plain:compileKotlin >"$roots" 2>&1; then
    echo "Local classes passed portable catalog root validation" >&2
    exit 1
fi
test "$(grep -E 'LocalRoots.kt.*Reflekt portable catalogOf requires a globally named class' "$roots" | sort -u | wc -l)" -eq 3
grep -E 'InvalidRoots.kt.*Reflekt portable catalogOf requires a globally named class. Member has no stable qualified name' "$roots"
test "$(grep -E 'InvalidRoots.kt.*Reflekt portable catalogOf requires named class literals' "$roots" | sort -u | wc -l)" -eq 2
if build -Pstrict=true :plain:compileKotlin :multi:compileKotlinJvm --continue >"$log" 2>&1; then
    echo "The portable plugin disabled JVM diagnostics" >&2
    exit 1
fi
for file in Plain Platform; do
    grep -E "$file.kt.*Reflekt STRICT: primaryConstructor" "$log"
done
grep -E 'Plain.kt.*Reflekt STRICT: catalogOf .*foreign\.Foreign .*foreign\.Marker by name' "$log"
test "$(grep -E '\.kt.*Reflekt STRICT: catalogOf' "$log" | sort -u | wc -l)" -eq 1

# A compileOnly source marker is absent, then present, then absent again. Observe.kt stays unchanged.
catalog() {
    local mode=$1
    shift
    build --no-build-cache -PcatalogMode="$mode" "$@" >"$markers" 2>&1
}
markers=build/consumer-$version/joint-markers.log
for policy in HYBRID REPORT; do
    catalog "$policy" :observer:clean :observer:run || { cat "$markers"; exit 1; }
    grep -Fxq 'Portable markers [library.Visible, library.Local]' "$markers"
    test "$(grep -Ec "Observe.kt:[0-9]+:[0-9]+ Reflekt $policy: catalogOf .*markers.LintHint on library.Service" "$markers")" -eq 3
done
catalog REPORT -PwithMarkers :observer:run || { cat "$markers"; exit 1; }
grep -Fxq 'Portable markers [library.Visible, markers.LintHint, library.Local]' "$markers"
catalog REPORT :observer:run || { cat "$markers"; exit 1; }
grep -Fxq 'Portable markers [library.Visible, library.Local]' "$markers"
if catalog STRICT :observer:compileKotlin; then echo 'Missing SOURCE marker passed STRICT' >&2; exit 1; fi
test "$(grep -Ec 'Observe.kt:[0-9]+:[0-9]+ Reflekt STRICT: catalogOf .*markers.LintHint on library.Service' "$markers")" -eq 3
catalog STRICT -PwithMarkers -PtypedMarker :observer:run || { cat "$markers"; exit 1; }
grep -Fxq 'Direct SOURCE marker OK' "$markers"
if catalog HYBRID -PmissingRetained :observer:compileKotlin; then echo 'Missing BINARY marker was dropped' >&2; exit 1; fi
grep -E 'Retained.kt.*catalogOf cannot resolve markers.BinaryHint on library.Retained' "$markers"
