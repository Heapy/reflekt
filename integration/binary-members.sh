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
sourceSets.main { java.srcDir("../frozen") }
application { mainClass = "frozen.FrozenKt" }
EOF
done
# Keep the raw interface out of the library index. Run the same probe with and without Full.
cat >> "$folder/lib/build.gradle.kts" <<'EOF'
reflekt {
    val owners = if (providers.gradleProperty("internalIndex").orNull == "v2") setOf("raw.MethodParent", "raw.PropertyParent", "raw.CollisionParent") else emptySet()
    indexIncludes.set(setOf("shared.*") + owners)
}
EOF
cat >> "$folder/probe/build.gradle.kts" <<'EOF'
reflekt { indexIncludes.set(setOf("frozen.*")) }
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
cat >> "$folder/lite/build.gradle.kts" <<'EOF'
dependencies { implementation(project(":lib")) }
kotlin.sourceSets.main { kotlin.setSrcDirs(listOf("../context-lite")) }
application { mainClass = "frozen.LiteContextKt" }
EOF
mkdir -p "$folder/frozen" "$folder/context-lite" "$folder/lib/src/main/java/external"
cp "$folder/binary-members/LiteContext.kt" "$folder/context-lite/"
cp "$folder"/binary-members/{Across,Boundaries,Context,Covariant,Excluded,Internal}.kt "$folder/frozen/"
cp "$folder/binary-members/LocalShadow.java" "$folder/frozen/"
cp "$folder"/binary-members/{Contracts,InternalParent}.kt "$folder/lib/src/main/kotlin/"
cp "$folder/binary-members/InternalPaths.java" "$folder/lib/src/main/java/external/"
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
    "$dir/bin/$module" "$module" "${tag##*-}" > "$folder/$tag-$module.txt"
    java -cp "$dir/lib/*:$folder/$module/build/optional/*" frozen.FrozenKt callbacks > "$folder/$tag-$module-callbacks.txt"
    grep '^receiver-argument ' "$folder/$tag-$module.txt" > "$folder/$tag-$module-markers.txt"
    diff -u "$folder/$tag-$module-markers.txt" "$folder/$tag-$module-callbacks.txt"
    java -cp "$dir/lib/*:$folder/$module/build/optional/*" frozen.FrozenKt raw > "$folder/$tag-$module-raw.txt"
    java -cp "$dir/lib/*:$folder/$module/build/optional/*" frozen.BoundariesKt full > "$folder/$tag-$module-boundary.txt"
}

lite_context() {
    local installed=$1 dir=$folder/lite/build/install/lite/lib optional=$folder/probe/build/optional
    for jar in "$dir"/*.jar; do
        case ${jar##*/} in
            reflekt-fallback-*|kotlin-reflect-*)
                echo "Unexpected Lite owner dependency: $jar" >&2; exit 1 ;;
        esac
    done
    for first in owner plugin; do
        java -cp "$dir/*:$optional/kotlin-reflect-$version.jar" \
            frozen.LiteContextKt "$optional/reflekt-fallback-2.0.0-SNAPSHOT.jar" "$installed" "$first"
    done
}

test_pair() {
    local mode=$1
    shift
    for revision in v1 v2; do
        cp "$folder/binary-members/$revision/Parent.kt" "$folder/lib/src/main/kotlin/Dependency.kt"
        cp "$folder/binary-members/$revision/Facet.kt" "$folder/lib/src/main/kotlin/Facet.kt"
        cp "$folder/binary-members/$revision/JavaParent.java" "$folder/lib/src/main/java/external/"
        local log=$folder/$mode-$revision.log
        ./gradlew -p "$folder" -Pcompiler="$version" -PinternalIndex="$revision" --no-build-cache --console=plain "$@" \
            :oracle:clean :probe:clean :lite:clean :lib:clean :probe:installDist :probe:optionalClasspath \
            :oracle:installDist :lite:installDist > "$log" 2>&1 ||
            { tail -60 "$log" >&2; exit 1; }
        cp "$folder/lib/build/libs/lib.jar" "$folder/$mode-$revision.jar"
        cp "$folder/lite/build/install/lite/lib/lite.jar" "$folder/$mode-$revision-lite.jar"
        # Even with no JAR swap, private and public rows can occur in a different order with Full.
        lite_context "$revision"
        for module in oracle probe; do
            cp "$folder/$module/build/install/$module/lib/$module.jar" "$folder/$mode-$revision-$module.jar"
            run "$module" "$mode-$revision"
        done
        local baseline="$folder/$mode-$revision-oracle.txt"
        grep -Fxq 'captured [String]' "$baseline"
        grep -Fxq 'distinct [CharSequence, Number]' "$baseline"
        grep -Fxq 'receiver-argument literal [true, true]' "$baseline"
        grep -Fxq 'receiver-argument outside [true, true]' "$baseline"
        test "$(grep -c '^receiver-argument ' "$baseline")" -eq 6
        test "$(grep -c '^covariant ' "$baseline")" -eq 4
        test "$(grep -c '^generic ' "$baseline")" -eq 2
        diff -u "$folder/$mode-$revision-oracle.txt" "$folder/$mode-$revision-probe.txt"
        diff -u "$folder/$mode-$revision-oracle-raw.txt" "$folder/$mode-$revision-probe-raw.txt"
        diff -u "$folder/$mode-$revision-oracle-boundary.txt" "$folder/$mode-$revision-probe-boundary.txt"
        for module in oracle probe; do
            java -cp "$folder/$module/build/install/$module/lib/*" frozen.BoundariesKt minimal > "$folder/$mode-$revision-$module-bare.txt"
        done
        diff -u "$folder/$mode-$revision-oracle-bare.txt" "$folder/$mode-$revision-probe-bare.txt"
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
            diff -u "$folder/$mode-$change-oracle-boundary.txt" "$folder/$mode-$base-$change-$module-boundary.txt"
        done
        cp "$folder/$mode-$base-lite.jar" "$folder/lite/build/install/lite/lib/lite.jar"
        cp "$folder/$mode-$change.jar" "$folder/lite/build/install/lite/lib/lib.jar"
        lite_context "$change"
        # The shared parent sees stdlib and Full. Only the child supplies the fallback service.
        local optional=$folder/probe/build/optional
        for first in owner plugin; do
            java -cp "$folder/probe/build/install/probe/lib/*:$optional/kotlin-reflect-$version.jar" \
                frozen.ContextKt "$optional/reflekt-fallback-2.0.0-SNAPSHOT.jar" "$change" "$first"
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
cp "$folder/binary-members/Excluded.kt" "$folder/strict/"
cat > "$folder/strict/JavaChild.kt" <<'EOF'
package frozen
import kotlin.reflect.full.*
open class JavaChild : external.JavaParent() { fun mine() = 3 }
class JavaLeaf : JavaChild()
fun javaMembers() = JavaChild::class.members
fun javaMethods() = JavaLeaf::class.memberFunctions
fun javaDeclared() = JavaChild::class.declaredMembers
EOF
cat > "$folder/strict/Shadow.kt" <<'EOF'
package frozen
import kotlin.reflect.full.*
class Shadow : external.InternalPaths.Shadow()
fun inheritedKey() = Shadow::class.memberFunctions.single { it.name == "key" }
fun declaredKeys() = Shadow::class.declaredMembers
EOF
cat > "$folder/strict/Stable.kt" <<'EOF'
package excluded
open class LocalBase { fun local() = 1 }
class Local : LocalBase()
class Builtin : java.io.Serializable
fun siblings() = Local::class.members
fun bootstrap() = Builtin::class.members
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
for op in members memberFunctions; do
    grep -E "JavaChild.kt.*Reflekt STRICT: $op .*indexed operation may require JVM fallback" "$log"
done
for op in members memberFunctions memberProperties; do
    grep -E "Excluded.kt.*Reflekt STRICT: $op .*indexed operation may require JVM fallback" "$log"
done
grep -E 'Shadow.kt:4:[0-9]+ Reflekt STRICT: memberFunctions .*indexed operation may require JVM fallback' "$log"
# The collection and its fused single are separate source sites.
test "$(grep -cE 'Excluded.kt.*Reflekt STRICT: members .*indexed operation may require JVM fallback' "$log")" -eq 2
if grep -E '(Stable.kt.*Reflekt STRICT|Reflekt STRICT: declaredMembers)' "$log"; then exit 1; fi
