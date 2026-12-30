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
dependencies {
    implementation(project(":lib"))
    compileOnly(project(":foreign"))
}
kotlin.sourceSets.main { kotlin.setSrcDirs(listOf("../frozen")) }
sourceSets.main { java.srcDir("../frozen") }
application { mainClass = "frozen.FrozenKt" }
EOF
done
# Keep the raw interface out of the library index. Run the same probe with and without Full.
cat >> "$folder/lib/build.gradle.kts" <<'EOF'
reflekt {
    val owners = if (providers.gradleProperty("internalIndex").orNull == "v2") {
        setOf("raw.MethodParent", "raw.PropertyParent", "raw.CollisionParent", "raw.OrderContract", "raw.OrderBase")
    } else setOf("raw.SplitContract", "raw.SplitBase")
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
val other = if (providers.gradleProperty("compiler").get().startsWith("2.5.")) "2.4.21" else "2.5.0"
val otherStdlib = configurations.detachedConfiguration(
    dependencies.create("org.jetbrains.kotlin:kotlin-stdlib:$other")
).apply { isTransitive = false }
tasks.register<Sync>("optionalClasspath") {
    from(optional)
    from(otherStdlib) { into("other") }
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
cp "$folder"/binary-members/{GenericSlots,MissingSignatures}.kt "$folder/frozen/"
cp "$folder"/binary-members/{Across,ArrayBounds,Boundaries,BoundChild,Bridges,Context,Coverage,Excluded,FieldSlots,Internal,Order,PlatformCalls,RawArrays,RelayArrays,WriterViews}.kt "$folder/frozen/"
cp "$folder"/compiler_oracles/{ArrayViews,KotlinRelays,PlatformTypes,ProjectionViews,RawViews}.kt "$folder/frozen/"
cp "$folder"/binary-members/{DelayedLabels,KotlinArrays}.kt "$folder/lib/src/main/kotlin/"
cp "$folder"/binary-members/{ArrayParent,JavaBounds,PlatformNumbers,RawParent}.java "$folder/lib/src/main/java/external/"
cp "$folder"/binary-members/{LocalBounded,LocalRaw,LocalShadow}.java "$folder/frozen/"
# Leave unindexed platform edges at 0 and 1. Truncating a contributor to five or
# six bits must fail when an unchanged client is run with the replacement library.
{
    echo 'package frozen'
    parents='java.io.Serializable, java.util.RandomAccess'
    for ((i = 3; i < 64; i++)); do
        echo "interface Pad$i"
        parents+=", Pad$i"
        case $i in
            31|32|63) echo "interface Position$((i + 1)) : $parents, shared.First, shared.Indirect" ;;
        esac
    done
} > "$folder/frozen/Positions.kt"
cp "$folder"/binary-members/{Contracts,InternalParent,OrderParents}.kt "$folder/lib/src/main/kotlin/"
cp "$folder/binary-members/InternalPaths.java" "$folder/lib/src/main/java/external/"
container=''
if [[ $version == 2.5.0 ]]; then container='check(fn.container == type)'; fi
sed "s|// CHECK_CONTAINER|$container|" "$folder/binary-members/Frozen.kt" > "$folder/frozen/Frozen.kt"

signature_views() {
    local cp=$1 output=$2
    java -cp "$cp" frozen.ProjectionViewsKt > "$output"
    java -cp "$cp" frozen.PlatformTypesKt >> "$output"
    java -cp "$cp" frozen.RawViewsKt >> "$output"
    java -cp "$cp" frozen.KotlinRelaysKt >> "$output"
    java -cp "$cp" frozen.WriterViewsKt >> "$output"
    java -cp "$cp" frozen.PlatformCallsKt
    grep -q '^platform.types|' "$output"
    grep -q '^raw.views|' "$output"
    grep -q '^kotlin.relays|' "$output"
    test "$(grep -c '^writer.views|' "$output")" -eq 3
}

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
    java -cp "$dir/lib/*:$folder/$module/build/optional/*" frozen.CoverageKt "${tag##*-}" full "$version"
    local slots=$folder/$tag-$module-generic-slots.txt
    java -cp "$dir/lib/*" frozen.GenericSlotsKt "$module" > "$slots"
    if [[ $module == probe ]]; then
        local expected=$folder/$tag-oracle-generic-slots.txt
        diff -u "$expected" "$slots"
        java -cp "$dir/lib/*:$folder/probe/build/optional/kotlin-reflect-$version.jar" \
            frozen.GenericSlotsKt "$module" > "$slots-full"
        diff -u "$expected" "$slots-full"
        java -cp "$dir/lib/*" frozen.CoverageKt "${tag##*-}" bare "$version"
    fi
    "$dir/bin/$module" "$module" "${tag##*-}" > "$folder/$tag-$module.txt"
    java -cp "$dir/lib/*" frozen.ArrayBoundsKt "$version-$module"
    java -cp "$dir/lib/*" frozen.BoundChildKt "$version-$module" > "$folder/$tag-$module-bounds.txt"
    java -cp "$dir/lib/*" frozen.RawArraysKt "$version-$module" >> "$folder/$tag-$module-bounds.txt"
    java -cp "$dir/lib/*" frozen.RelayArraysKt "$version-$module" >> "$folder/$tag-$module-bounds.txt"
    java -cp "$dir/lib/*" frozen.FieldSlotsKt "$version-$module"
    local projections=$folder/$tag-$module-projections.txt
    signature_views "$dir/lib/*" "$projections"
    if [[ $module == probe ]]; then
        # A dependency can supply Full without installing the fallback adapter.
        # Its parameter keys must not replace more complete indexed facts.
        local full="$dir/lib/*:$folder/$module/build/optional/kotlin-reflect-$version.jar"
        java -cp "$full" frozen.ArrayBoundsKt "$version-$module"
        java -cp "$full" frozen.BoundChildKt "$version-$module" > "$folder/$tag-$module-bounds-full.txt"
        java -cp "$full" frozen.RawArraysKt "$version-$module" >> "$folder/$tag-$module-bounds-full.txt"
        java -cp "$full" frozen.RelayArraysKt "$version-$module" >> "$folder/$tag-$module-bounds-full.txt"
        diff -u "$folder/$tag-$module-bounds.txt" "$folder/$tag-$module-bounds-full.txt"
        java -cp "$dir/lib/*:$folder/$module/build/optional/*" frozen.FieldSlotsKt "$version-$module"
        signature_views "$dir/lib/*:$folder/$module/build/optional/*" "$projections-full"
        diff -u "$projections" "$projections-full"
    fi
    java -cp "$dir/lib/*" frozen.BridgesKt > "$folder/$tag-$module-bridges.txt"
    grep -q '^array.views|' "$folder/$tag-$module-bridges.txt"
    test "$(grep -c '^bridge ' "$folder/$tag-$module-bridges.txt")" -eq 2
    test "$(grep -c '^hidden-bridge ' "$folder/$tag-$module-bridges.txt")" -eq 5
    local loads='1, 2, 3, 4, 5, 6'
    if [[ $version == 2.4.* ]]; then loads='5, 5, 5, 5, 5, 6'; fi
    grep -Fxq "delayed-bridge [$loads]" "$folder/$tag-$module-bridges.txt"
    test "$(grep -c '^default-method ' "$folder/$tag-$module-bridges.txt")" -eq 2
    test "$(grep -c '^evolving ' "$folder/$tag-$module-bridges.txt")" -eq 3
    java -cp "$dir/lib/*:$folder/$module/build/optional/*" frozen.FrozenKt callbacks > "$folder/$tag-$module-callbacks.txt"
    grep '^receiver-argument ' "$folder/$tag-$module.txt" > "$folder/$tag-$module-markers.txt"
    diff -u "$folder/$tag-$module-markers.txt" "$folder/$tag-$module-callbacks.txt"
    java -cp "$dir/lib/*:$folder/$module/build/optional/*" frozen.FrozenKt raw > "$folder/$tag-$module-raw.txt"
    java -cp "$dir/lib/*:$folder/$module/build/optional/*" frozen.BoundariesKt full > "$folder/$tag-$module-boundary.txt"
}

mixed_stdlib() {
    local tag=$1 module dir jar cp baseline=$folder/$1-order.txt
    local variants=("$folder/probe/build/optional/other"/kotlin-stdlib-*.jar)
    [[ ${#variants[@]} == 1 && -s ${variants[0]} && ${variants[0]##*/} != kotlin-stdlib-"$version".jar ]]
    java -cp "$folder/oracle/build/install/oracle/lib/*" frozen.InternalKt "$version" oracle > "$baseline"
    test "$(grep -c '^method-order ' "$baseline")" -eq 4
    test "$(grep -c '^property-order ' "$baseline")" -eq 4
    for module in oracle probe; do
        dir=$folder/$module/build/install/$module/lib
        cp=${variants[0]}
        for jar in "$dir"/*.jar; do
            case ${jar##*/} in kotlin-stdlib-*.jar) continue ;; esac
            cp=$cp:$jar
        done
        java -cp "$cp" frozen.InternalKt "$version" "$module" > "$folder/$tag-order-$module.txt"
        diff -u "$baseline" "$folder/$tag-order-$module.txt"
    done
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

signature_dependencies() {
    local oracle=$folder/oracle/build/install/oracle/lib probe=$folder/probe/build/install/probe/lib
    local full=$folder/probe/build/optional/kotlin-reflect-$version.jar state extra
    for state in present absent; do
        extra=''
        if [[ $state == present ]]; then extra=:$folder/foreign/build/libs/foreign.jar; fi
        java -cp "$oracle/*$extra" frozen.MissingSignaturesKt "$version" "$state" oracle
        java -cp "$probe/*$extra" frozen.MissingSignaturesKt "$version" "$state" indexed
        java -cp "$probe/*:$full$extra" frozen.MissingSignaturesKt "$version" "$state" indexed
    done
}

test_pair() {
    local mode=$1
    shift
    for revision in v1 v2; do
        local modifier=''
        if [[ $revision == v2 ]]; then modifier=override; fi
        sed "s|/\* OVERRIDE \*/|$modifier|" "$folder/binary-members/Covariant.kt" > "$folder/frozen/Covariant.kt"
        cp "$folder/binary-members/$revision/Parent.kt" "$folder/lib/src/main/kotlin/Dependency.kt"
        local type=String
        if [[ $revision == v2 ]]; then type=CharSequence; fi
        sed "s/REVISION_TYPE/$type/g" "$folder/binary-members/ActionSlots.kt" > "$folder/lib/src/main/kotlin/ActionSlots.kt"
        # Kotlin and explicit Java List have the same JVM descriptor but different declaration variance.
        local list=List
        if [[ $revision == v2 ]]; then list=java.util.List; fi
        sed "s/edited(input: List</edited(input: $list</" "$folder/binary-members/ProjectionParent.kt" \
            > "$folder/lib/src/main/kotlin/ProjectionParent.kt"
        sed "s/REVISION/$revision/g" "$folder/binary-members/HiddenLabels.kt" > "$folder/lib/src/main/kotlin/HiddenLabels.kt"
        cp "$folder/binary-members/$revision/Facet.kt" "$folder/lib/src/main/kotlin/Facet.kt"
        cp "$folder/binary-members/$revision/JavaParent.java" "$folder/lib/src/main/java/external/"
        local log=$folder/$mode-$revision.log
        ./gradlew -p "$folder" -Pcompiler="$version" -PinternalIndex="$revision" --no-build-cache --console=plain "$@" \
            :oracle:clean :probe:clean :lite:clean :lib:clean :probe:installDist :probe:optionalClasspath \
            :oracle:installDist :lite:installDist :foreign:jar > "$log" 2>&1 ||
            { tail -60 "$log" >&2; exit 1; }
        if [[ $revision == v1 ]]; then signature_dependencies; fi
        cp "$folder/lib/build/libs/lib.jar" "$folder/$mode-$revision.jar"
        cp "$folder/lite/build/install/lite/lib/lite.jar" "$folder/$mode-$revision-lite.jar"
        # Even with no JAR swap, private and public rows can occur in a different order with Full.
        lite_context "$revision"
        for module in oracle probe; do
            cp "$folder/$module/build/install/$module/lib/$module.jar" "$folder/$mode-$revision-$module.jar"
            run "$module" "$mode-$revision"
        done
        if [[ $revision == v2 ]]; then mixed_stdlib "$mode-$revision"; fi
        local baseline="$folder/$mode-$revision-oracle.txt"
        test "$(grep -c '^partial-order ' "$baseline")" -eq 2
        test "$(grep -c '^property-order ' "$baseline")" -eq 4
        test "$(grep -c '^intersection-order ' "$baseline")" -eq 5
        grep -Fxq 'captured [String]' "$baseline"
        grep -Fxq 'distinct [CharSequence, Number]' "$baseline"
        grep -Fxq 'receiver-argument literal [true, true]' "$baseline"
        grep -Fxq 'receiver-argument outside [true, true]' "$baseline"
        test "$(grep -c '^receiver-argument ' "$baseline")" -eq 6
        test "$(grep -c '^covariant ' "$baseline")" -eq 6
        local inputs=2
        if [[ $revision == v2 ]]; then inputs=1; fi
        grep -Fxq "rebound [$inputs, true, child:x]" "$baseline"
        grep -Fxq 'projected-array ArrayChild 4' "$baseline"
        grep -Fxq 'projected-array BoxedChild 4' "$baseline"
        test "$(grep -c '^projection ' "$baseline")" -eq 6
        test "$(grep -c '^specific-result ' "$baseline")" -eq 12
        test "$(grep -c '^specific-result .* T, false]' "$baseline")" -eq 4
        test "$(grep -c '^specific-result .* java\.lang\.Void, true]' "$baseline")" -eq 4
        test "$(grep -c '^specific-result .* java\.lang\.Void, false]' "$baseline")" -eq 4
        test "$(grep -c "^recursive .*-$revision$" "$baseline")" -eq 8
        test "$(grep -c "^intersection .*-$revision, .*-$revision]" "$baseline")" -eq 4
        test "$(grep -c '^generic ' "$baseline")" -eq 2
        diff -u "$folder/$mode-$revision-oracle.txt" "$folder/$mode-$revision-probe.txt"
        local projections=$folder/$mode-$revision-oracle-projections.txt
        local first=+
        if [[ $version-$revision == 2.4.21-v1 ]]; then first='='; fi
        test "$(grep '^projection.views|' "$projections" | cut -d'|' -f3 | cut -c1)" = "$first"
        diff -u "$projections" "$folder/$mode-$revision-probe-projections.txt"
        diff -u "$folder/$mode-$revision-oracle-bridges.txt" "$folder/$mode-$revision-probe-bridges.txt"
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
            diff -u "$folder/$mode-$change-oracle-projections.txt" "$folder/$mode-$base-$change-$module-projections.txt"
            diff -u "$folder/$mode-$change-oracle-raw.txt" "$folder/$mode-$base-$change-$module-raw.txt"
            diff -u "$folder/$mode-$change-oracle-boundary.txt" "$folder/$mode-$base-$change-$module-boundary.txt"
        done
        # A synthetic JVM bridge belongs to the frozen child. Full can read its old annotations.
        diff -u "$folder/$mode-$base-$change-oracle-bridges.txt" "$folder/$mode-$base-$change-probe-bridges.txt"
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
open class Shadow : external.InternalPaths.Shadow()
fun inheritedKey() = Shadow::class.memberFunctions.single { it.name == "key" }
fun declaredKeys() = Shadow::class.declaredMembers
class Relayed : Shadow() { override fun key() = 87 }
fun relayedKeys() = Relayed::class.memberFunctions
fun declaredKey() = Relayed::class.declaredMemberFunctions
EOF
cat > "$folder/strict/Stable.kt" <<'EOF'
package excluded
open class LocalBase { fun local() = 1 }
class Local : LocalBase()
class Builtin : java.io.Serializable
fun siblings() = Local::class.members
fun bootstrap() = Builtin::class.members
EOF
cat > "$folder/strict/Bridge.kt" <<'EOF'
package frozen
import kotlin.reflect.full.*
class Bridge : shared.HiddenPort<String>, shared.HiddenService()
fun bridgeMembers() = Bridge::class.members
fun bridgeDeclared() = Bridge::class.declaredMembers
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
grep -E 'Shadow.kt:7:[0-9]+ Reflekt STRICT: memberFunctions .*indexed operation may require JVM fallback' "$log"
grep -E 'Bridge.kt:4:[0-9]+ Reflekt STRICT: members .*indexed operation may require JVM fallback' "$log"
# The collection and its fused single are separate source sites.
test "$(grep -cE 'Excluded.kt.*Reflekt STRICT: members .*indexed operation may require JVM fallback' "$log")" -eq 2
if grep -E '(Stable.kt.*Reflekt STRICT|Reflekt STRICT: declared(Members|MemberFunctions))' "$log"; then exit 1; fi
