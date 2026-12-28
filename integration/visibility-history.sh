#!/usr/bin/env bash
# A related class can change the answer without changing the ABI of the class in the query.
set -euo pipefail
cd "$(dirname "$0")/.."
export LC_ALL=C
version=${1:-2.5.0}
[[ "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || exit 2
dir=build/visibility-$version
clean=build/visibility-clean-$version
src=src/main/kotlin
for project in "$dir" "$clean" "$dir-members" "$clean-members"; do
    mkdir -p "$project/$src"
    cp integration/gradle.properties "$project/"
    sed '/^rootProject.name/,$d' integration/settings.gradle.kts > "$project/settings.gradle.kts"
    echo 'rootProject.name = "visibility"' >> "$project/settings.gradle.kts"
    cat > "$project/build.gradle.kts" <<'GRADLE'
plugins {
    kotlin("jvm")
    id("io.heapy.reflekt")
    application
}
application { mainClass = "query.MainKt" }
kotlin.compilerOptions.freeCompilerArgs.add("-Xverify-ir=error")
reflekt {
    val policy = providers.gradleProperty("policy").get()
    mode.set(io.heapy.reflekt.ReflectionMode.valueOf(policy))
    if (policy == "HYBRID") indexIncludes.set(
        if (projectDir.name.endsWith("-members")) setOf("api.MethodChild", "api.ParameterChild", "api.PropertyChild",
            "api.GetterChild", "api.SetterChild", "api.SetParameterChild")
        else setOf("api.State", "api.Loading")
    )
}
GRADLE
done

model() {
    local visibility=$1 retention=$2
    echo "package api; $visibility object Loading : State" > "$dir/$src/Loading.kt"
    echo "package api; class Catalog { $visibility class Entry }" > "$dir/$src/Catalog.kt"
    echo "package api; class Owner { $visibility companion object Named }" > "$dir/$src/Owner.kt"
    echo "package api; @Retention(AnnotationRetention.$retention) $visibility annotation class Tag" > "$dir/$src/Tag.kt"
}

query() {
    cat > "$dir/$src/$1.kt" <<KOTLIN
package query
import api.*
import kotlin.reflect.full.*
fun $1() = try { ($2).toString() } catch (_: UnsupportedOperationException) { "unavailable" }
KOTLIN
}

echo 'package api; sealed interface State' > "$dir/$src/State.kt"
echo 'package api; @Tag class Model' > "$dir/$src/Model.kt"
query sealedQuery 'State::class.sealedSubclasses.size'
query nestedQuery 'Catalog::class.nestedClasses.size'
query companionQuery 'Owner::class.companionObject?.simpleName'
query annotationsQuery 'Model::class.annotations.size'
cat > "$dir/$src/Main.kt" <<'KOTLIN'
package query
fun main() {
    println("state " + listOf(sealedQuery(), nestedQuery(), companionQuery(), annotationsQuery()))
}
KOTLIN

run() {
    local project=$1 tag=$2
    shift 2
    touch "$project/started"
    if ./gradlew -p "$project" -Pcompiler="$version" -Ppolicy="$policy" -Pkotlin.incremental=true \
        --no-build-cache --console=plain "$@" run > "$project/$tag.log" 2>&1; then
        grep '^state ' "$project/$tag.log" > "$project/$tag.txt"
        javap -p -c "$project"/build/classes/kotlin/main/api/ReflektIndex_*.class \
            "$project"/build/classes/kotlin/main/query/*QueryKt.class > "$project/$tag.bytecode"
    else
        local expected='^e: .*/([^/]+\.kt:[0-9]+:[0-9]+) Reflekt STRICT: ([^ ]+) \(indexed operation may require JVM fallback\)$'
        if grep '^e:' "$project/$tag.log" | grep -Ev "$expected"; then exit 1; fi
        sed -En "s#$expected#\\1 \\2#p" "$project/$tag.log" | sort > "$project/$tag.txt"
        test -s "$project/$tag.txt" || { tail -50 "$project/$tag.log"; exit 1; }
    fi
}

# Sealed parents appear in a Kotlin compile iteration without a dirty-member reason.
check_sources() {
    local tag=$1
    shift
    local reports=("$dir"/build/reports/kotlin-build/*.txt)
    local report=${reports[${#reports[@]}-1]}
    if [[ ! "$report" -nt "$dir/started" ]] || grep -Fq 'Non-incremental compilation' "$report"; then
        echo "Expected a fresh incremental report at $report" >&2
        exit 1
    fi
    sed -En 's|^    src/main/kotlin/([^ ]+)\.kt( <-.*)?$|\1|p' "$report" | sort -u > "$dir/$tag.sources"
    printf '%s\n' "$@" | sort -u | diff -u - "$dir/$tag.sources" || failed=1
}

failed=0
trial() {
    local tag=$1 expected=$2
    shift 2
    cp "$dir/$src"/*.kt "$clean/$src/"
    run "$dir" "$tag" "$@"
    run "$clean" "$tag" clean
    printf '%s\n' "$expected" > "$dir/$tag.expected"
    echo "Comparing $version $tag"
    sed -E 's/^[^ ]+\.kt:[0-9]+:[0-9]+ //' "$clean/$tag.txt" | diff -u "$dir/$tag.expected" - || failed=1
    diff -u "$clean/$tag.txt" "$dir/$tag.txt" || failed=1
    if grep -q '^state ' "$clean/$tag.txt" && grep -q '^state ' "$dir/$tag.txt"; then
        diff -u "$clean/$tag.bytecode" "$dir/$tag.bytecode" > "$dir/$tag.diff" || {
            head -24 "$dir/$tag.diff"
            failed=1
        }
    fi
}

visible='state [1, 1, Named, 1]'
for policy in HYBRID STRICT; do
    model public RUNTIME
    trial "$policy-public" "$visible" clean
    model internal RUNTIME
    if [[ $policy == STRICT ]]; then
        trial "$policy-internal" $'annotations\nnestedClasses\nsealedSubclasses'
    else
        trial "$policy-internal" 'state [unavailable, unavailable, Named, unavailable]'
    fi
    affected=(Catalog Loading Owner State Tag Model annotationsQuery companionQuery nestedQuery)
    if [[ $policy == STRICT ]]; then affected+=(sealedQuery); fi
    check_sources "$policy-internal" "${affected[@]}"
    model public RUNTIME
    trial "$policy-restored" "$visible"
    # Kotlin performs a clean compilation after the expected STRICT compilation failure.
    if [[ $policy == HYBRID ]]; then check_sources "$policy-restored" "${affected[@]}"; fi
    # Isolate the companion from other failing queries so STRICT has to execute the internal case.
    echo 'package api; class Owner { internal companion object Named }' > "$dir/$src/Owner.kt"
    trial "$policy-internal-owner" "$visible"
    check_sources "$policy-internal-owner" Owner companionQuery
    echo 'package api; class Owner { private companion object Named }' > "$dir/$src/Owner.kt"
    if [[ $policy == STRICT ]]; then
        trial "$policy-private-owner" 'companionObject'
    else
        trial "$policy-private-owner" 'state [1, 1, unavailable, 1]'
    fi
    check_sources "$policy-private-owner" Owner companionQuery
    model public RUNTIME
    trial "$policy-public-owner" "$visible"
    if [[ $policy == HYBRID ]]; then check_sources "$policy-public-owner" Owner companionQuery; fi
    model public BINARY
    trial "$policy-binary" 'state [1, 1, Named, 0]'
    check_sources "$policy-binary" Tag Model annotationsQuery
    model public RUNTIME
    trial "$policy-runtime" "$visible"
    check_sources "$policy-runtime" Tag Model annotationsQuery
done
# Prove both the local specialization and a cross-file lookup through the index.
echo 'package api; open class Root; fun localCount() = Root::class.sealedSubclasses.size' > "$dir/$src/State.kt"
echo 'package api; object Loading : Root()' > "$dir/$src/Loading.kt"
query sealedQuery 'listOf(Root::class.sealedSubclasses.size, localCount())'
trial nonsealed 'state [[0, 0], 1, Named, 1]'
# Separate child files prove each dependency, even when only one kind of annotation is present.
policy=HYBRID
dir="$dir-members"
clean="$clean-members"
kinds=(Method Parameter Property Getter Setter SetParameter)
children=()
for kind in "${kinds[@]}"; do
    echo "package api; class ${kind}Child : ${kind}Base()" > "$dir/$src/${kind}Child.kt"
    children+=("${kind}Child")
done
cat > "$dir/$src/Base.kt" <<'KOTLIN'
package api
open class MethodBase { @Tag fun route() = 0 }
open class ParameterBase { fun route(@Tag n: Int) = n }
open class PropertyBase { @Tag val count = 1 }
open class GetterBase { @get:Tag val count = 1 }
open class SetterBase { @set:Tag var count = 1 }
open class SetParameterBase { @setparam:Tag var count = 1 }
KOTLIN
cat > "$dir/$src/MemberQuery.kt" <<'KOTLIN'
package query
import api.*
import kotlin.reflect.*
import kotlin.reflect.full.*

private fun KClass<*>.route() = memberFunctions.single { it.name == "route" }
private fun KClass<*>.count() = memberProperties.single { it.name == "count" }
private fun KClass<*>.writer() = (count() as KMutableProperty<*>).setter
private fun read(annotations: () -> List<Annotation>) = try {
    annotations().joinToString { it.annotationClass.simpleName!! }.ifEmpty { "none" }
} catch (_: kotlin.jvm.KotlinReflectionNotSupportedError) { "requiresFull" }

fun memberQuery() = listOf(
    read { MethodChild::class.route().annotations },
    read { ParameterChild::class.route().parameters.last().annotations },
    read { PropertyChild::class.count().annotations },
    read { GetterChild::class.count().getter.annotations },
    read { SetterChild::class.writer().annotations },
    read { SetParameterChild::class.writer().parameters.last().annotations }
)
KOTLIN
echo 'package query; fun main() = println("state " + memberQuery())' > "$dir/$src/Main.kt"
for phase in binary runtime restored visible internal public; do
    visibility=public
    retention=RUNTIME
    value=Tag
    case $phase in
        binary|restored) retention=BINARY; value=none ;;
        internal) visibility=internal; value=requiresFull ;;
    esac
    echo "package api; @Retention(AnnotationRetention.$retention) $visibility annotation class Tag" > "$dir/$src/Tag.kt"
    expected="state [$value, $value, $value, $value, $value, $value]"
    if [[ $phase == binary ]]; then
        trial "$phase" "$expected" clean
    else
        trial "$phase" "$expected"
        check_sources "$phase" Tag Base "${children[@]}"
    fi
done
exit "$failed"
