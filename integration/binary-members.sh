#!/usr/bin/env bash
# Reuse both application binaries unchanged. Compare each library swap with a clean Full build.
set -euo pipefail
cd "$(dirname "$0")/.."
version=${1:-2.5.0}
[[ "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || exit 2
folder=build/binary-members-$version
python3 integration/sync_consumer.py "$folder"
for module in oracle probe; do
    cat >> "$folder/$module/build.gradle.kts" <<'EOF'
dependencies { implementation(project(":lib")) }
kotlin.sourceSets.main { kotlin.setSrcDirs(listOf("../frozen")) }
application { mainClass = "frozen.FrozenKt" }
EOF
done
# Keep the raw interface out of the library index. Run the same probe with and without Full.
cat >> "$folder/lib/build.gradle.kts" <<'EOF'
reflekt { indexIncludes.set(setOf("shared.*")) }
EOF
cat >> "$folder/probe/build.gradle.kts" <<'EOF'
val optional by configurations.creating {
    isCanBeConsumed = false
    isTransitive = false
}
dependencies {
    optional("io.heapy.reflekt:reflekt-fallback:2.0.0-SNAPSHOT")
    optional(kotlin("reflect"))
}
tasks.register<Sync>("optionalClasspath") {
    from(optional)
    into(layout.buildDirectory.dir("optional"))
}
if (providers.gradleProperty("policy").isPresent) {
    kotlin.sourceSets.main { kotlin.setSrcDirs(listOf("../strict")) }
}
EOF
mkdir -p "$folder/frozen"
container=''
if [[ $version == 2.5.0 ]]; then container='check(fn.container == type)'; fi
sed "s|// CHECK_CONTAINER|$container|" "$folder/binary-members/Frozen.kt" > "$folder/frozen/Frozen.kt"

run() {
    local module=$1 tag=$2
    local dir=$folder/$module/build/install/$module
    if [[ $module == probe ]]; then
        for jar in "$dir"/lib/*.jar; do
            case ${jar##*/} in
                kotlin-reflect-*|kotlinx.reflect.lite-*|reflekt-lite-*|reflekt-fallback-*)
                    echo "Unexpected reflection dependency in probe: $jar" >&2; exit 1 ;;
            esac
        done
    fi
    "$dir/bin/$module" "$module" > "$folder/$tag-$module.txt"
    java -cp "$dir/lib/*:$folder/$module/build/optional/*" frozen.FrozenKt raw > "$folder/$tag-$module-raw.txt"
}

test_pair() {
    local mode=$1
    shift
    for revision in v1 v2; do
        cp "$folder/binary-members/$revision/Parent.kt" "$folder/lib/src/main/kotlin/Dependency.kt"
        cp "$folder/binary-members/$revision/Facet.kt" "$folder/lib/src/main/kotlin/Facet.kt"
        local log=$folder/$mode-$revision.log
        ./gradlew -p "$folder" -Pcompiler="$version" --no-build-cache --console=plain "$@" \
            :oracle:clean :probe:clean :lib:clean :probe:installDist :probe:optionalClasspath :oracle:installDist > "$log" 2>&1 ||
            { tail -60 "$log" >&2; exit 1; }
        cp "$folder/lib/build/libs/lib.jar" "$folder/$mode-$revision.jar"
        for module in oracle probe; do
            cp "$folder/$module/build/install/$module/lib/$module.jar" "$folder/$mode-$revision-$module.jar"
            run "$module" "$mode-$revision"
        done
        diff -u "$folder/$mode-$revision-oracle.txt" "$folder/$mode-$revision-probe.txt"
        diff -u "$folder/$mode-$revision-oracle-raw.txt" "$folder/$mode-$revision-probe-raw.txt"
        "$folder/probe/build/install/probe/bin/probe" raw > "$folder/$mode-$revision-minimal.txt"
        diff -u "$folder/$mode-$revision-oracle-raw.txt" "$folder/$mode-$revision-minimal.txt"
    done
    for pair in "v1 v2" "v2 v1"; do
        read -r base change <<< "$pair"
        for module in oracle probe; do
            local dir=$folder/$module/build/install/$module
            cp "$folder/$mode-$base-$module.jar" "$dir/lib/$module.jar"
            cp "$folder/$mode-$change.jar" "$dir/lib/lib.jar"
            run "$module" "$mode-$base-$change"
            diff -u "$folder/$mode-$change-oracle.txt" "$folder/$mode-$base-$change-$module.txt"
            diff -u "$folder/$mode-$change-oracle-raw.txt" "$folder/$mode-$base-$change-$module-raw.txt"
        done
    done
    echo "Frozen inherited members matched Full in both directions ($version, $mode)"
}
test_pair optimized
test_pair disabled -PdisabledOptimizations=all

# Source visibility does not guarantee a current provider for an external marker.
mkdir -p "$folder/strict"
cp "$folder/binary-members/v1/Facet.kt" "$folder/lib/src/main/kotlin/Facet.kt"
cat > "$folder/strict/Unsupported.kt" <<'EOF'
package frozen
import kotlin.reflect.full.*
open class Child : shared.Solid(), raw.Facet { fun mine() = 2 }
class Leaf : Child()
fun enumerate() = Child::class.members
fun fields() = Child::class.memberProperties
fun inherited() = Leaf::class.memberFunctions
fun declared() = Child::class.declaredMembers
EOF
log="$folder/marker-STRICT.log"
if ./gradlew -p "$folder" -Pcompiler="$version" -Ppolicy=STRICT --no-build-cache --console=plain \
    :probe:compileKotlin --rerun > "$log" 2>&1; then
    echo "STRICT accepted an unverified external interface" >&2
    exit 1
fi
for op in members memberProperties memberFunctions; do
    grep -E "Unsupported.kt.*Reflekt STRICT: $op .*indexed operation may require JVM fallback" "$log"
done
if grep -E "Unsupported.kt.*Reflekt STRICT: declaredMembers" "$log"; then exit 1; fi
