#!/usr/bin/env bash
# Keep the owner and its query in different files. Kotlin IC may recompile either file alone.
set -euo pipefail
cd "$(dirname "$0")/.."
version=${1:-2.5.0}
[[ "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || exit 2
case ${2:-all} in
    private|nested|strict|proof|invalidated|internal|excluded|strict-private|report|private-excluded|metadata|named|retry|fusion|annotation-access|companion|defaults|external-defaults|unindexed-defaults|history-controls|all) ;;
    *) echo "Unknown edit sequence $2" >&2; exit 2 ;;
esac
# The unindexed dependency history changes the project graph. Run it in its own fixture.
if [[ ${2:-all} == all ]]; then integration/query-history.sh "$version" unindexed-defaults; fi
folder=build/query-history-$version
src="$folder/history/src/main/kotlin"
python3 integration/sync_consumer.py "$folder"
mkdir -p "$src"
echo 'include("history")' >> "$folder/settings.gradle.kts"
cat > "$folder/history/build.gradle.kts" <<'GRADLE'
plugins {
    kotlin("jvm")
    id("io.heapy.reflekt")
    application
}
application { mainClass = "query.QueryKt" }
reflekt {
    lite.set(providers.gradleProperty("useLite").map(String::toBooleanStrict).orElse(false))
    fallback.set(providers.gradleProperty("full").map(String::toBooleanStrict).orElse(false))
    mode.set(providers.gradleProperty("mode").map { io.heapy.reflekt.ReflectionMode.valueOf(it) }
        .orElse(io.heapy.reflekt.ReflectionMode.HYBRID))
    indexIncludes.set(setOf("api.Changing", "api.Catalog", "api.Catalog.*", "api.Model", "query.Outer", "query.Plain"))
}
GRADLE
compile() {
    local tag=$1
    shift
    touch "$folder/started"
    ./gradlew -p "$folder" -Pcompiler="$version" -Pkotlin.incremental=true --no-build-cache --console=plain \
        "$@" :history:run > "$folder/$tag.log" 2>&1 || { tail -50 "$folder/$tag.log"; return 1; }
    grep '^state ' "$folder/$tag.log" | tee "$folder/$tag.txt"
}
assert_recompiled() {
    local reports=("$folder"/build/reports/kotlin-build/*.txt)
    local report=${reports[${#reports[@]}-1]} changed
    [[ "$report" -nt "$folder/started" ]] || { echo "Missing fresh Kotlin build report" >&2; exit 1; }
    changed=$(sed -n 's|^ *history/src/main/kotlin/\([^ ]*\) <-.*|\1|p' "$report" | sort -u)
    if [[ "$changed" != "$(printf '%s.kt\n' "$@" | sort -u)" ]] || grep -Fq 'Non-incremental compilation' "$report"; then
        echo "Expected only $* to recompile. See $report" >&2
        grep -E ' <-|incremental compilation' "$report" >&2 || true
        exit 1
    fi
}
bytecode() {
    javap -p -c "$folder/history/build/classes/kotlin/main/query/QueryKt.class" > "$folder/$1.bytecode"
}
change() {
    echo "package api; class Changing(val name: String) { $1 }" > "$src/Changing.kt"
}
query() {
    cat > "$src/Query.kt" <<'KOTLIN'
package query
import api.*
import kotlin.reflect.full.*
KOTLIN
    echo "fun main() { println(\"state \" + ($1)) }" >> "$src/Query.kt"
}
check_edit() {
    local tag=$1
    shift
    compile "$tag-initial" :history:clean "$@"
    echo '// Recompile the consumer without the declarations it queries.' >> "$src/Query.kt"
    compile "$tag-edited" "$@"
    assert_recompiled Query
    diff -u "$folder/$tag-initial.txt" "$folder/$tag-edited.txt"
}
strict_edit() {
    local tag=$1 visibility=$2 state
    echo 'package api; class Model(val n: Int)' > "$src/Model.kt"
    query 'Model::class.members.size'
    compile "$tag-base" :history:clean -Pmode=STRICT
    grep -Fxq 'state 4' "$folder/$tag-base.txt"
    echo "package api; class Model(val n: Int) { $visibility inline fun <reified T> matches(x: Any) = x is T }" > "$src/Model.kt"
    local -a accepted=() extra
    for state in changed clean; do
        extra=()
        if [[ $state == clean ]]; then extra+=(:history:clean); fi
        touch "$folder/started"
        if ./gradlew -p "$folder" -Pcompiler="$version" -Pkotlin.incremental=true --no-build-cache --console=plain \
            -Pmode=STRICT "${extra[@]}" :history:compileKotlin >"$folder/$tag-$state.log" 2>&1; then
            accepted+=("$state")
        else
            python3 integration/mode_diagnostics.py "$folder/$tag-$state.log" --query STRICT --expect members:4:47
        fi
        if [[ $state == changed ]]; then assert_recompiled Model Query; fi
    done
    if (( ${#accepted[@]} )); then echo "STRICT accepted $visibility reified after ${accepted[*]}" >&2; exit 1; fi
    echo 'package api; class Model(val n: Int)' > "$src/Model.kt"
    compile "$tag-restored" -Pmode=STRICT
    diff -u "$folder/$tag-base.txt" "$folder/$tag-restored.txt"
}
change ''
echo 'package api; class Catalog { class Entry }' > "$src/Catalog.kt"
cat > "$src/Model.kt" <<'KOTLIN'
package api

class Model(val n: Int)
open class Base
internal class Settings : Base()
class Excluded(val value: Int = 7)
KOTLIN
case ${2:-all} in
    private|all)
        query 'Changing::class.declaredMemberProperties.map { it.name }.sorted()'
        compile public :history:clean
        grep -Fxq 'state [name]' "$folder/public.txt"
        change 'private val secret = 1'
        compile private
        assert_recompiled Changing
        compile private-clean :history:clean
        grep -Fxq 'state [name, secret]' "$folder/private-clean.txt"
        diff -u "$folder/private-clean.txt" "$folder/private.txt"
        change ''
        compile restored
        assert_recompiled Changing
        diff -u "$folder/public.txt" "$folder/restored.txt"
        ;;&
    nested|all)
        # Private nested classes are available through Full. The index must drop the stale public list.
        nested_snapshot() {
            local classes="$folder/history/build/classes/kotlin/main"
            find "$classes" -name 'ReflektIndex_*.class' -type f -exec shasum -a 256 '{}' + | LC_ALL=C sort > "$folder/$1.sha"
            test -s "$folder/$1.sha"
        }
        cat > "$src/Query.kt" <<'KOTLIN'
package query
import api.Catalog
import io.heapy.reflekt.index.indexedEntry

fun main() {
    val table = indexedEntry(Catalog::class)!!.details.nestedClasses?.map { it.simpleName }
    val observed = try {
        Catalog::class.nestedClasses.map { it.simpleName }.sortedBy { it }.toString()
    } catch (failure: UnsupportedOperationException) {
        failure.javaClass.name
    }
    println("state $table / $observed")
}
KOTLIN
        for full in false true; do
            expected='java.lang.UnsupportedOperationException'
            if [[ $full == true ]]; then expected='[Entry]'; fi
            echo 'package api; class Catalog { class Entry }' > "$src/Catalog.kt"
            compile nested-public :history:clean -Pfull=$full
            grep -Fxq 'state [Entry] / [Entry]' "$folder/nested-public.txt"
            nested_snapshot nested-public
            echo 'package api; class Catalog { private class Entry }' > "$src/Catalog.kt"
            compile nested-hidden -Pfull=$full
            assert_recompiled Catalog
            nested_snapshot nested-hidden
            if cmp -s "$folder/nested-public.sha" "$folder/nested-hidden.sha"; then
                echo "Public provider survived after Entry became private" >&2
                exit 1
            fi
            compile nested-clean :history:clean -Pfull=$full
            nested_snapshot nested-clean
            grep -Fxq "state null / $expected" "$folder/nested-clean.txt"
            diff -u "$folder/nested-hidden.txt" "$folder/nested-clean.txt"
            diff -u "$folder/nested-hidden.sha" "$folder/nested-clean.sha"
        done
        ;;&
    strict|all)
        query 'Model::class.isFinal'
        check_edit flag -Pmode=STRICT
        grep -Fxq 'state true' "$folder/flag-edited.txt"
        compile flag-index -Pmode=STRICT -PdisabledOptimizations=all
        diff -u "$folder/flag-edited.txt" "$folder/flag-index.txt"
        query 'Model::class.memberProperties.map { it.name }'
        check_edit strict-properties -Pmode=STRICT
        compile properties-index -Pmode=STRICT -PdisabledOptimizations=all
        grep -Fxq 'state [n]' "$folder/strict-properties-edited.txt"
        diff -u "$folder/strict-properties-edited.txt" "$folder/properties-index.txt"
        ;;&
    internal|all)
        query 'Settings::class.superclasses.map { it.simpleName }'
        check_edit internal
        grep -Fxq 'state [Base]' "$folder/internal-edited.txt"
        ;;&
    excluded|all)
        query 'listOf(Excluded::class.isFinal, Excluded::class.memberProperties.single().name, Excluded::class.createInstance().value)'
        check_edit excluded
        compile disabled -PdisabledOptimizations=all
        grep -Fxq 'state [true, value, 7]' "$folder/excluded-initial.txt"
        diff -u "$folder/excluded-initial.txt" "$folder/disabled.txt"
        ;;&
    proof|all)
        cat > "$src/Query.kt" <<'KOTLIN'
package query
import api.Model
import kotlin.reflect.KClass
import kotlin.reflect.full.*
import kotlinx.reflect.lite.jvm.kotlin as asLite

fun main() {
    val type: KClass<Model> = Model::class
    val instance = Model(9)
    println("state " + listOf(
        type.cast(instance).n, type.safeCast(0), Model::class.cast(instance).n,
        Model::class.safeCast("bad"), Model::class.java.asLite.isFinal,
        Model::class.memberProperties.map { it.name },
        Model::class.superclasses.map { it.simpleName },
    ))
}
KOTLIN
        echo 'package api; class Model(val n: Int) { private fun secret() = n }' > "$src/Model.kt"
        compile proof-index :history:clean -Pmode=STRICT -PuseLite=true -PdisabledOptimizations=all
        grep -Fxq 'state [9, null, 9, null, true, [n], [Any]]' "$folder/proof-index.txt"
        check_edit proof -Pmode=STRICT -PuseLite=true
        diff -u "$folder/proof-edited.txt" "$folder/proof-index.txt"
        ;;&
    invalidated|all)
        strict_edit strict-public public
        ;;&
    strict-private|all)
        strict_edit strict-private private
        ;;&
    report|all)
        echo 'package api; class Model(val n: Int)' > "$src/Model.kt"
        query 'Model::class.members.size'
        compile report-before :history:clean -Pmode=REPORT -Pfull=true --info
        grep -Fxq 'state 4' "$folder/report-before.txt"
        echo 'package api; class Model(val n: Int) { private inline fun <reified T> test(x: Any) = x is T }' > "$src/Model.kt"
        compile report-private -Pmode=REPORT -Pfull=true --info
        grep -Fxq 'state 5' "$folder/report-private.txt"
        assert_recompiled Model Query
        check_edit report -Pmode=REPORT -Pfull=true --info
        diff -u "$folder/report-private.txt" "$folder/report-initial.txt"
        for phase in report-private report-initial report-edited; do
            python3 integration/mode_diagnostics.py "$folder/$phase.log" --query REPORT --expect members:4:47
        done
        ;;&
    private-excluded|all)
        echo 'package api; class Excluded(val value: Int = 7)' > "$src/Model.kt"
        query 'Excluded::class.memberProperties.map { it.name }.sorted()'
        compile excluded-before :history:clean -Pfull=true
        grep -Fxq 'state [value]' "$folder/excluded-before.txt"
        echo 'package api; class Excluded(val value: Int = 7) { private val secret = 1 }' > "$src/Model.kt"
        compile excluded-secret -Pfull=true
        assert_recompiled Model Query
        bytecode excluded-secret
        compile excluded-secret-clean :history:clean -Pfull=true
        bytecode excluded-secret-clean
        grep -Fxq 'state [secret, value]' "$folder/excluded-secret-clean.txt"
        diff -u "$folder/excluded-secret-clean.txt" "$folder/excluded-secret.txt"
        diff -u "$folder/excluded-secret-clean.bytecode" "$folder/excluded-secret.bytecode"
        echo '// Only the query changes' >> "$src/Query.kt"
        compile excluded-query -Pfull=true
        assert_recompiled Query
        diff -u "$folder/excluded-secret-clean.txt" "$folder/excluded-query.txt"
        cp "$folder/history/build/classes/kotlin/main/api/Excluded.class" "$folder/secret.class"
        echo '// No ABI or reflection change' >> "$src/Model.kt"
        compile excluded-comment -Pfull=true
        assert_recompiled Model
        cmp "$folder/history/build/classes/kotlin/main/api/Excluded.class" "$folder/secret.class"
        echo 'package api; class Excluded(val value: Int = 7) { private val secret = 2 }' > "$src/Model.kt"
        compile excluded-body -Pfull=true
        assert_recompiled Model
        diff -u "$folder/excluded-secret-clean.txt" "$folder/excluded-body.txt"
        echo 'package api; class Excluded(val value: Int = 7)' > "$src/Model.kt"
        compile excluded-restored -Pfull=true
        assert_recompiled Model Query
        diff -u "$folder/excluded-before.txt" "$folder/excluded-restored.txt"
        ;;&
    metadata|all)
        annotated() {
            echo "package api; annotation class Tag(val text: String); @Tag(\"$1\") class Excluded { $2 class Entry }" > "$src/Model.kt"
        }
        annotated before ''
        query 'listOf(Excluded::class.annotations.filterIsInstance<Tag>().single().text, Excluded::class.nestedClasses.map { it.simpleName })'
        compile metadata-before :history:clean -Pfull=true
        grep -Fxq 'state [before, [Entry]]' "$folder/metadata-before.txt"
        annotated after ''
        compile metadata-argument -Pfull=true
        assert_recompiled Model Query
        compile metadata-argument-clean :history:clean -Pfull=true
        grep -Fxq 'state [after, [Entry]]' "$folder/metadata-argument-clean.txt"
        diff -u "$folder/metadata-argument-clean.txt" "$folder/metadata-argument.txt"
        annotated after private
        compile metadata-private -Pfull=true
        assert_recompiled Model Query
        bytecode metadata-private
        compile metadata-private-clean :history:clean -Pfull=true
        bytecode metadata-private-clean
        grep -Fxq 'state [after, [Entry]]' "$folder/metadata-private-clean.txt"
        diff -u "$folder/metadata-private-clean.txt" "$folder/metadata-private.txt"
        diff -u "$folder/metadata-private-clean.bytecode" "$folder/metadata-private.bytecode"
        ;;&
    named|all)
        echo 'package api; class Excluded(val value: Int) { private fun other() = 0 }' > "$src/Model.kt"
        query 'try { Excluded::class.members.single { it.name == "value" }.name } catch (_: IllegalArgumentException) { "duplicates" }'
        check_edit named-before
        grep -Fxq 'state value' "$folder/named-before-edited.txt"
        compile named-index :history:clean -Pfull=true
        grep -Fxq 'state value' "$folder/named-index.txt"
        echo 'package api; class Excluded(val value: Int) { private fun value() = 0 }' > "$src/Model.kt"
        compile named-overload -Pfull=true
        assert_recompiled Model Query
        check_edit named-after -Pfull=true
        grep -Fxq 'state duplicates' "$folder/named-after-initial.txt"
        diff -u "$folder/named-after-initial.txt" "$folder/named-overload.txt"
        ;;&
    retry|all)
        echo 'package api; class Excluded { suspend fun load() = 1 }' > "$src/Model.kt"
        query 'try { Excluded::class.memberFunctions.map { it.name }.sorted() } catch (_: UnsupportedOperationException) { "unavailable" }'
        compile retry-before :history:clean
        grep -Fxq 'state unavailable' "$folder/retry-before.txt"
        echo 'package api; class Excluded' > "$src/Model.kt"
        compile retry-changed
        assert_recompiled Model Query
        bytecode retry-changed
        compile retry-clean :history:clean
        bytecode retry-clean
        grep -Fxq 'state [equals, hashCode, toString]' "$folder/retry-clean.txt"
        diff -u "$folder/retry-clean.txt" "$folder/retry-changed.txt"
        diff -u "$folder/retry-clean.bytecode" "$folder/retry-changed.bytecode"
        ;;&
    fusion|all)
        echo 'package api; class Model(val n: Int)' > "$src/Model.kt"
        query 'Model::class.members.single { it.name == "n" }.name'
        check_edit fused
        grep -Fxq 'state n' "$folder/fused-edited.txt"
        bytecode fused
        grep -q 'indexedSingleMember:' "$folder/fused.bytecode"
        if grep -q 'iterator:' "$folder/fused.bytecode"; then exit 1; fi
        compile unfused -PdisabledOptimizations=MEMBER_LOOKUP_FUSION
        diff -u "$folder/fused-edited.txt" "$folder/unfused.txt"
        bytecode unfused
        grep -q 'iterator:' "$folder/unfused.bytecode"
        ;;&
    companion|all)
        # Outer and Model are included without their companions. Catalog includes its nested classes.
        echo 'package api; annotation class Tag(val text: String); @Tag("remote") class Model { companion object Named }' > "$src/Model.kt"
        echo 'package api; class Catalog { companion object }' > "$src/Catalog.kt"
        cat > "$src/Query.kt" <<'KOTLIN'
package query
import api.*
import io.heapy.reflekt.index.lookup
import kotlin.reflect.full.*

class Plain
private var started = false
class Outer { companion object { init { started = true } } }

fun main() {
    check(Plain::class.annotations.isEmpty())
    check(Plain::class.companionObject == null && Plain::class.companionObjectInstance == null)
    check(Outer::class.companionObject == Outer.Companion::class && !started)
    check(Outer::class.companionObjectInstance === Outer.Companion && started)
    check(Model::class.annotations.filterIsInstance<Tag>().single().text == "remote")
    check(Model::class.companionObject == Model.Named::class)
    check(Model::class.companionObjectInstance === Model.Named)
    check(Catalog::class.companionObject == Catalog.Companion::class)
    check(Catalog::class.companionObjectInstance === Catalog.Companion)
    check(lookup.find("query.Outer.Companion") == null && lookup.find("api.Model.Named") == null)
    check(lookup.find("api.Catalog.Companion") == Catalog.Companion::class)
    println("state OK")
}
KOTLIN
        compile companion-direct :history:clean -Pmode=STRICT
        compile companion-disabled -PdisabledOptimizations=QUERY_SPECIALIZATION
        check_edit companion-strict -Pmode=STRICT -PdisabledOptimizations=QUERY_SPECIALIZATION
        for tag in companion-direct companion-disabled companion-strict-edited; do
            grep -Fxq 'state OK' "$folder/$tag.txt"
        done
        bytecode companion-strict
        test "$(grep -c 'ClassOperation.COMPANION_OBJECT:' "$folder/companion-strict.bytecode")" -eq 4
        test "$(grep -c 'ClassOperation.COMPANION_OBJECT_INSTANCE:' "$folder/companion-strict.bytecode")" -eq 2
        test "$(grep -c 'ClassOperation.ANNOTATIONS:' "$folder/companion-strict.bytecode")" -eq 2
        if grep -q 'kotlin/reflect/full/' "$folder/companion-strict.bytecode"; then exit 1; fi
        echo 'package api; private annotation class Secret; @Secret class Model { private companion object }' > "$src/Model.kt"
        query 'listOf(Model::class.annotations, Model::class.companionObject, Model::class.companionObjectInstance)'
        for mode in STRICT REPORT; do
            log="$folder/companion-private-$mode.log"
            if ./gradlew -p "$folder" -Pcompiler="$version" -Pmode="$mode" -PdisabledOptimizations=QUERY_SPECIALIZATION \
                --console=plain --info --no-build-cache :history:compileKotlin >"$log" 2>&1; then
                [[ $mode == REPORT ]]
            else
                [[ $mode == STRICT ]]
            fi
            python3 integration/mode_diagnostics.py "$log" --query "$mode" --expect \
                annotations:4:54 companionObject:4:80 companionObjectInstance:4:110
        done
        ;;&
    annotation-access|companion|defaults|external-defaults|unindexed-defaults|history-controls|all)
        # Fresh Reflekt and plain Full compile the exact same sources in their own output trees.
        # Neither clean task can reset the IC history that the next edit will use.
        echo 'include("fresh", "plain")' >> "$folder/settings.gradle.kts"
        mkdir -p "$folder/fresh" "$folder/plain"
        # Provider names include the Kotlin module. Match it so every generated class is comparable.
        echo 'kotlin.compilerOptions.moduleName.set("history")' >> "$folder/history/build.gradle.kts"
        {
            echo 'import org.objectweb.asm.*'
            cat "$folder/history/build.gradle.kts" integration/query-history-classes.gradle.kts
        } > "$folder/fresh/build.gradle.kts"
        cat > "$folder/plain/build.gradle.kts" <<'GRADLE'
plugins {
    kotlin("jvm")
    application
}
dependencies { implementation(kotlin("reflect")) }
application { mainClass = "query.QueryKt" }
GRADLE
        for lane in fresh plain; do
            cat >> "$folder/$lane/build.gradle.kts" <<'GRADLE'
kotlin.sourceSets.main { kotlin.setSrcDirs(listOf("../history/src/main/kotlin")) }
tasks.named<JavaExec>("run") { systemProperty("lane", project.name) }
GRADLE
        done
        clean_controls=(:fresh:clean :plain:clean)
        cross_check() {
            local tag=$1 expected=$2 dirty=$3
            shift 3
            if [[ $dirty == clean ]]; then
                compile "$tag" :history:clean "$@"
            else
                compile "$tag" "$@"
                local -a changed
                read -ra changed <<< "$dirty"
                assert_recompiled "${changed[@]}"
            fi
            local log="$folder/$tag-oracle.log"
            ./gradlew -p "$folder" -Pcompiler="$version" --no-build-cache --console=plain "$@" \
                "${clean_controls[@]}" :fresh:run :plain:run :fresh:compareClasses >"$log" 2>&1 ||
                { tail -50 "$log"; exit 1; }
            { cat "$folder/$tag.txt"; grep '^state ' "$log"; } | LC_ALL=C sort > "$folder/$tag-results.txt"
            printf "state %s %s\n" fresh "$expected" ic "$expected" plain "$expected" |
                diff -u - "$folder/$tag-results.txt"
        }
        ;;&
    annotation-access|history-controls|all)
        cat > "$src/Query.kt" <<'KOTLIN'
package query
import api.*

private fun read(values: List<Annotation>): String {
    val ref = values.filterIsInstance<Ref>().single()
    check(ref.type == ref.values.single() && ref.type == ref.other.types.single())
    return ref.type.java.simpleName
}

fun main() {
    val observed = listOf(read(Model::class.annotations), read(Excluded::class.annotations),
        read(Container.Child::class.annotations), read(PublicOnly::class.annotations))
    println("state " + System.getProperty("lane", "ic") + " " + observed.joinToString("/"))
}
KOTLIN
        for phase in base query changed restored public hidden; do
            token=Hidden visibility=private dirty="Model Query"
            if [[ $phase == public ]]; then visibility=public; fi
            if [[ $phase == base ]]; then dirty=clean; fi
            if [[ $phase == changed ]]; then token=Changed; fi
            if [[ $phase == query ]]; then
                echo '// Only the query is recompiled from this point.' >> "$src/Query.kt"
                dirty=Query
            else
                cat > "$src/Model.kt" <<KOTLIN
package api
import kotlin.reflect.KClass
annotation class Nested(val types: Array<KClass<*>>)
annotation class Ref(val type: KClass<*>, val values: Array<KClass<*>>, val other: Nested)

$visibility class $token { companion object { init { error("class literal initialized") } } }
@Ref($token::class, [$token::class], Nested([$token::class]))
class Excluded { companion object { init { error("annotated owner initialized") } } }

@Ref($token::class, [$token::class], Nested([$token::class]))
class Model

class Container {
    private class Inside
    @Ref(Inside::class, [Inside::class], Nested([Inside::class]))
    class Child
}

@Ref(String::class, [String::class], Nested([String::class]))
class PublicOnly
KOTLIN
            fi
            cross_check "access-$phase" "$token/$token/Inside/String" "$dirty" -Pmode=STRICT
            bytecode "access-$phase"
            accessors=("$folder"/history/build/classes/kotlin/main/api/ReflektAnnotations_*.class)
            count=0
            for accessor in "${accessors[@]}"; do
                [[ "$accessor" != *'$'* ]] || continue
                javap -v "$accessor" > "$folder/access-$phase-$count.holder"
                grep -Eq '^  flags: .*ACC_SYNTHETIC' "$folder/access-$phase-$count.holder"
                count=$((count + 1))
            done
            if [[ $phase == public ]]; then
                test "$count" = 1
                grep -q 'class api/Hidden' "$folder/access-$phase.bytecode"
            else
                test "$count" = 2
                ! grep -q 'class api/Hidden' "$folder/access-$phase.bytecode" || exit 1
            fi
            if grep -Eq 'class api/(Changed|Container\$Inside)' "$folder/access-$phase.bytecode"; then
                echo "A private class reference escaped into the query" >&2
                exit 1
            fi
        done
        cross_check access-full 'Hidden/Hidden/Inside/String' clean -Pfull=true -PdisabledOptimizations=all
        ;;&
    companion|history-controls|all)
        cat > "$src/Query.kt" <<'KOTLIN'
package query
import api.*
import kotlin.reflect.full.*
fun main() {
    val type = Model::class.companionObject
    val instance = try {
        Model::class.companionObjectInstance?.javaClass?.simpleName
    } catch (failure: Exception) {
        "${failure.javaClass.name}/${failure.cause?.javaClass?.name}"
    }
    println("state " + System.getProperty("lane", "ic") + " " + type?.simpleName + "/" + instance)
}
KOTLIN
        for phase in base hidden reread restored; do
            tag=visibility-$phase
            visibility=public expected=Named/Named dirty="Model Query"
            if [[ $phase == base ]]; then dirty=clean; fi
            if [[ $phase == hidden || $phase == reread ]]; then
                visibility=private expected=Named/java.lang.IllegalAccessException/null
            fi
            if [[ $phase == reread ]]; then
                echo '// Read the private companion from the previous class file.' >> "$src/Query.kt"
                dirty=Query
            else
                echo "package api; class Model { $visibility companion object Named }" > "$src/Model.kt"
            fi
            cross_check "$tag" "$expected" "$dirty" -Pmode=REPORT -Pfull=true -PdisabledOptimizations=QUERY_SPECIALIZATION --info
            for log in "$folder/$tag.log" "$folder/$tag-oracle.log"; do
                grep -q '^i: Reflekt compilation report: calls=3 ' "$log"
                if [[ $visibility == private ]]; then
                    python3 integration/mode_diagnostics.py "$log" --query REPORT --expect \
                        companionObject:5:29 companionObjectInstance:7:22
                elif grep -F 'Reflekt REPORT:' "$log"; then exit 1; fi
            done
        done
        ;;&
    defaults|history-controls|all)
        # Query has no source dependency on Label. The compiler must track the annotation lookup.
        cat > "$src/Model.kt" <<'KOTLIN'
package api
@Label class Model
@Label class Excluded
@Label("fixed") @Bundle([Label("nested")]) class Bound
@Bundle([Label()]) class Wrapped
annotation class Bundle(val entries: Array<Label>)
fun read(tags: List<Annotation>) = (tags.single() as Label).text
fun readLayer(tags: List<Annotation>) = (tags.single() as Layer).entries.single().text
fun readNested(tags: List<Annotation>) = tags.filterIsInstance<Bundle>().single().entries.single().text
fun bound(tags: List<Annotation>): String {
    check(readNested(tags) == "nested")
    return tags.filterIsInstance<Label>().single().text
}
KOTLIN
        # A direct @Label in this file would mask the missing lookup of the nested default.
        cat > "$src/Nested.kt" <<'KOTLIN'
package query
import api.*
fun nested() = readNested(Wrapped::class.annotations)
KOTLIN
        # The default expression lives in a third file. Neither owner nor query mentions Label.
        cat > "$src/Layer.kt" <<'KOTLIN'
package api
annotation class Layer(val entries: Array<Label> = [Label()])
KOTLIN
        cat > "$src/Catalog.kt" <<'KOTLIN'
package api
@Layer class Catalog
@Layer class Unindexed
KOTLIN
        cat > "$src/Defaults.kt" <<'KOTLIN'
package query
import api.*
fun implicit() = listOf(readLayer(Catalog::class.annotations), readLayer(Unindexed::class.annotations))
KOTLIN
        cat > "$src/Query.kt" <<'KOTLIN'
package query
import api.*
import kotlin.reflect.full.*
fun main() {
    val values = listOf(
        read(Model::class.annotations),
        read(Excluded::class.annotations),
        bound(Bound::class.annotations),
        nested()
    ) + implicit()
    println("state " + System.getProperty("lane", "ic") + " " + values)
}
KOTLIN
        for phase in base owner binary edited reread restored; do
            value=initial dirty="Catalog Defaults Label Layer Model Nested Query"
            if [[ $phase == base ]]; then dirty=clean; fi
            if [[ $phase == edited || $phase == reread ]]; then value=edited; fi
            if [[ $phase == owner ]]; then
                echo '// Rebuild the indexed owner using the compiled annotation class.' >> "$src/Model.kt"
                dirty=Model
            elif [[ $phase == binary ]]; then
                echo '// Reload the outer annotation default from Layer.class.' >> "$src/Defaults.kt"
                dirty=Defaults
            elif [[ $phase == reread ]]; then
                echo '// Query only. Use the existing declaration and annotation binaries.' >> "$src/Query.kt"
                dirty=Query
            else
                echo "package api; annotation class Label(val text: String = \"$value\")" > "$src/Label.kt"
            fi
            cross_check "defaults-$phase" "[$value, $value, fixed, $value, $value, $value]" "$dirty" -Pmode=STRICT
        done
        ;;&
    unindexed-defaults)
        echo 'include("ordinary", "cleanOrdinary")' >> "$folder/settings.gradle.kts"
        library="$folder/ordinary/src/main/kotlin"
        mkdir -p "$library" "$folder/cleanOrdinary"
        for project in ordinary cleanOrdinary; do
            cat > "$folder/$project/build.gradle.kts" <<'GRADLE'
plugins { kotlin("jvm") }
kotlin.compilerOptions.moduleName.set("ordinary")
GRADLE
        done
        echo 'kotlin.sourceSets.main { kotlin.setSrcDirs(listOf("../ordinary/src/main/kotlin")) }' \
            >> "$folder/cleanOrdinary/build.gradle.kts"
        clean_controls+=(:cleanOrdinary:clean)
        for lane in history fresh plain; do
            project=cleanOrdinary
            if [[ $lane == history ]]; then project=ordinary; fi
            echo "dependencies { implementation(project(\":$project\")) }" >> "$folder/$lane/build.gradle.kts"
            if [[ $lane == plain ]]; then
                echo 'kotlin.sourceSets.main { kotlin.exclude("Provider.kt") }' >> "$folder/$lane/build.gradle.kts"
            else
                echo 'application { mainClass = "query.ProviderKt" }' >> "$folder/$lane/build.gradle.kts"
            fi
        done
        # The reader stays in the library. Neither owner nor query mentions Inner in its source.
        cat > "$library/Outer.kt" <<'KOTLIN'
package external
annotation class Outer(val inner: Inner = Inner())
annotation class Leaf(val side: String, val left: Outer = Outer(), val right: Outer = Outer())
annotation class Branch(val left: Leaf = Leaf("left"), val right: Leaf = Leaf("right"))
annotation class Envelope(val entries: Array<Branch> = [Branch(), Branch()])
fun read(tags: List<Annotation>) = (tags.single() as Outer).inner.value
fun readDeep(tags: List<Annotation>) = (tags.single() as Envelope).entries.flatMap {
    check(it.left.side == "left" && it.right.side == "right")
    listOf(it.left.left, it.left.right, it.right.left, it.right.right)
}.map { it.inner.value }.distinct().single()
KOTLIN
        echo 'package api; annotation class Catalog(val text: String = "control")' > "$src/Catalog.kt"
        cat > "$src/Model.kt" <<'KOTLIN'
package api
import external.Outer
@Outer class Model
@Outer class Excluded
KOTLIN
        # A separate pair prevents the immediate Outer lookup from masking a missing recursive lookup.
        cat > "$src/Changing.kt" <<'KOTLIN'
package api
import external.Envelope
@Envelope class Changing
@Envelope class UnindexedChanging
KOTLIN
        cat > "$src/Deep.kt" <<'KOTLIN'
package query
import api.*
import external.readDeep
fun deep() = listOf(readDeep(Changing::class.annotations), readDeep(UnindexedChanging::class.annotations))
KOTLIN
        cat > "$src/Provider.kt" <<'KOTLIN'
package query
import api.Catalog
import external.Outer
import io.heapy.reflekt.index.annotationDefaults
import io.heapy.reflekt.index.indexedEntry
fun main(args: Array<String>) {
    check(args.isEmpty())
    check(indexedEntry(Catalog::class) != null)
    check(annotationDefaults(Catalog::class)?.invoke("text") == "control")
    check(indexedEntry(Outer::class) == null && annotationDefaults(Outer::class) == null)
    println("provider local=control external=absent")
    main()
}
KOTLIN
        cat > "$src/Query.kt" <<'KOTLIN'
package query
import api.*
import external.read
fun main() {
    val values = listOf(read(Model::class.annotations), read(Excluded::class.annotations)) + deep()
    println("state " + System.getProperty("lane", "ic") + " " + values)
}
KOTLIN
        classes="$folder/ordinary/build/classes/kotlin/main"
        for phase in base reread edited restored; do
            tag=ordinary-$phase
            value=old dirty="Changing Deep Model Query"
            if [[ $phase == base ]]; then dirty=clean; fi
            if [[ $phase == edited ]]; then value=new; fi
            if [[ $phase == reread ]]; then
                echo '// Reload both owners from their class files.' >> "$src/Query.kt"
                dirty=Query
            else
                echo "package external; annotation class Inner(val value: String = \"$value\")" > "$library/Inner.kt"
            fi
            cross_check "$tag" "[$value, $value, $value, $value]" "$dirty" -Pmode=STRICT
            for log in "$folder/$tag.log" "$folder/$tag-oracle.log"; do
                grep -Fxq 'provider local=control external=absent' "$log"
            done
            diff -r "$classes" "$folder/cleanOrdinary/build/classes/kotlin/main"
            # Repeated defaults must not expand the two branches into an exponential tree.
            javap -p -c "$folder/history/build/classes/kotlin/main/query/DeepKt.class" > "$folder/$tag.bytecode"
            count=$(grep -c 'IndexKt.annotationDefaults:' "$folder/$tag.bytecode" || true)
            if [[ $count -eq 0 || $count -gt 10 ]]; then
                echo "Expected 1–10 default lookups, found $count" >&2
                exit 1
            fi
            for name in Outer Leaf Branch Envelope; do
                if [[ $phase == base ]]; then cp "$classes/external/$name.class" "$folder/$name-before.class"; fi
                cmp "$folder/$name-before.class" "$classes/external/$name.class"
            done
        done
        ;;
    external-defaults|all)
        # Keep both consumers frozen. Only their annotation library can supply the new defaults.
        # Outer was itself compiled against :lib. Do not refresh it or either consumer on replacement.
        echo 'include("outer")' >> "$folder/settings.gradle.kts"
        mkdir -p "$folder/outer/src/main/kotlin"
        cat > "$folder/outer/build.gradle.kts" <<'GRADLE'
plugins {
    kotlin("jvm")
    id("io.heapy.reflekt")
}
dependencies { implementation(project(":lib")) }
reflekt {
    fallback.set(false)
    indexIncludes.set(setOf("external.Outer"))
}
GRADLE
        cat > "$folder/outer/src/main/kotlin/Outer.kt" <<'KOTLIN'
package external
@Text class InlineOwner
inline fun inlineDefault(transform: (String) -> String) =
    transform((InlineOwner::class.annotations.single() as Text).target)

annotation class Unindexed(val cells: Array<Text> = [Text(), Text("fixed")])
annotation class Outer(
    val text: Text = Text(),
    val kind: Kind = Kind(),
    val kinds: Kinds = Kinds(),
    val numbers: Numbers = Numbers(),
    val limit: Limit = Limit(),
    val cells: Array<Text> = [Text(), Text("fixed")],
)
KOTLIN
        for lane in history plain; do
            cat >> "$folder/$lane/build.gradle.kts" <<'GRADLE'
dependencies {
    implementation(project(":lib"))
    implementation(project(":outer"))
}
GRADLE
        done
        echo 'reflekt.indexIncludes.set(setOf("query.Indexed", "typed.Indexed", "typed.MixedIndexed"))' >> "$folder/history/build.gradle.kts"
        cat > "$src/Typed.kt" <<'KOTLIN'
package typed
import external.*
import kotlin.reflect.KClass

annotation class Local(val text: Text = Text())
@Local class LocalOwner
@Unindexed class MixedLiteral
@Unindexed class MixedIndexed
@Outer class Literal
@Outer class Indexed
@Outer(Text(), Kind(), Kinds(), Numbers(), Limit(), [Text(), Text("fixed")]) class Explicit
@Removed([]) class ExplicitEmpty
@Retained([]) class NestedEmpty
@Added([]) class AddedEmpty

fun effects(): List<String> {
    check(Gates.events.isEmpty())
    check((ExplicitEmpty::class.annotations.single() as Removed).entries.isEmpty())
    check((NestedEmpty::class.annotations.single() as Retained).entries.isEmpty())
    check((AddedEmpty::class.annotations.single() as Added).entries.isEmpty())
    return Gates.events
}

private fun read(tag: Outer) = listOf(
    tag.text.target,
    tag.kind.target.simpleName,
    tag.kinds.target.joinToString("/") { it.simpleName!! },
    tag.numbers.target.joinToString("/") { it.simpleName!! },
    tag.limit.target,
    tag.cells.joinToString("/") { it.target },
)
private fun indexed(type: KClass<*>) = read(type.annotations.single() as Outer)
private fun mixed(tags: List<Annotation>) = (tags.single() as Unindexed).cells.joinToString("/") { it.target }

fun probe(): List<Any?> {
    val explicit = read(Explicit::class.annotations.single() as Outer)
    val literal = read(Literal::class.annotations.single() as Outer)
    val local = (LocalOwner::class.annotations.single() as Local).text.target
    check(literal == explicit) { "Literal $literal differs from explicit $explicit" }
    check(indexed(Indexed::class) == explicit)
    check(local == explicit.first())
    // The plain K2 consumer also inlines the library body without any compiler plugin.
    check(inlineDefault { it } == explicit.first())
    val cells = mixed(MixedLiteral::class.annotations)
    check(cells == explicit.last()) { "Unindexed outer saw $cells instead of ${explicit.last()}" }
    check(mixed(MixedIndexed::class.annotations) == cells)
    return explicit
}
KOTLIN
        cat > "$src/Query.kt" <<'KOTLIN'
package query
import external.*
import kotlin.reflect.KClass
@Label class Direct
@Bundle([Label(code = 7)]) class Literal
@Envelope(Bundle([Label()])) class Indexed
@Bundle([Label("fixed", 9)], "fixed") class Explicit

fun indexed(type: KClass<*>): String {
    val outer = type.annotations.single() as Envelope
    val item = outer.data.entries.single()
    check(outer.stamp == item.text && outer.data.stamp == item.text)
    return item.text
}

fun main() {
    val direct = (Direct::class.annotations.single() as Label).text
    val bundle = Literal::class.annotations.single() as Bundle
    val literal = bundle.entries.single()
    val fixed = (Explicit::class.annotations.single() as Bundle).entries.single()
    check(bundle.stamp == literal.text && literal.code == 7 && fixed.code == 9)
    println("state " + listOf(direct, literal.text, indexed(Indexed::class), fixed.text))
    println("typed " + typed.probe())
    println("effects " + typed.effects())
}
KOTLIN
        for value in original updated; do
            kind=Old number=One bound=2147483647
            removed=' = [First.READY]' retained=' = [GateToken()]' added='' effects='[first, nested]'
            if [[ $value == updated ]]; then
                kind=New number=Two bound=-2147483648
                removed='' retained='' added=' = [Last.READY]' effects='[last]'
            fi
            cat > "$folder/lib/src/main/kotlin/ExternalLabel.kt" <<KOTLIN
package external
annotation class Label(val text: String = "$value", val code: Int = 17)
annotation class Bundle(val entries: Array<Label>, val stamp: String = "$value")
annotation class Envelope(val data: Bundle, val stamp: String = "$value")
interface Marker<T>
class Old : Marker<String>
class New : Marker<String>
class One : Marker<Int>
class Two : Marker<Int>
annotation class Text(val target: String = "$value")
annotation class Kind(val target: kotlin.reflect.KClass<out Marker<String>> = $kind::class)
annotation class Kinds(val target: Array<kotlin.reflect.KClass<out Marker<String>>> = [$kind::class, Old::class])
annotation class Numbers(val target: Array<kotlin.reflect.KClass<out Marker<Int>>> = [One::class, $number::class])
annotation class Limit(val target: Int = $bound)

object Gates { val events = mutableListOf<String>() }
enum class First { READY; init { Gates.events += "first" } }
enum class Middle { READY; init { Gates.events += "nested" } }
enum class Last { READY; init { Gates.events += "last" } }
annotation class GateToken(val gate: Middle = Middle.READY)
annotation class Removed(val entries: Array<First>$removed)
annotation class Retained(val entries: Array<GateToken>$retained, val other: Int = 0)
annotation class Added(val entries: Array<Last>$added)
KOTLIN
            tasks=(:lib:jar)
            if [[ $value == original ]]; then
                tasks=(:lib:clean :outer:clean :history:clean :plain:clean :history:installDist :plain:installDist)
            fi
            log="$folder/frozen-$value.log"
            ./gradlew -p "$folder" -Pcompiler="$version" --no-build-cache --console=plain "${tasks[@]}" \
                >"$log" 2>&1 || { tail -50 "$log"; exit 1; }
            if [[ $value == original ]]; then
                cp "$folder/lib/build/libs/lib.jar" "$folder/library-original.jar"
                # Confirm that only one intermediate annotation has a provider.
                javap -p -c "$folder/outer/build/classes/kotlin/main/external/"ReflektIndex_*.class > "$folder/outer.bytecode"
                grep -Fq 'class external/Outer' "$folder/outer.bytecode"
                if grep -Fq 'class external/Unindexed' "$folder/outer.bytecode"; then exit 1; fi
                if compgen -G "$folder/history/build/install/history/lib/kotlin-reflect-*.jar"; then exit 1; fi
            fi
            for lane in plain history; do
                root="$folder/$lane/build/install/$lane"
                if [[ $value == updated ]]; then cp "$folder/lib/build/libs/lib.jar" "$root/lib/lib.jar"; fi
                "$root/bin/$lane" > "$folder/frozen-$value-$lane.txt"
                cat "$folder/frozen-$value-$lane.txt"
                if [[ $value == updated ]]; then
                    cp "$folder/library-original.jar" "$root/lib/lib.jar"
                    "$root/bin/$lane" | diff -u "$folder/frozen-original-$lane.txt" -
                fi
            done
            grep -Fxq "state [$value, $value, $value, fixed]" "$folder/frozen-$value-plain.txt"
            grep -Fxq "typed [$value, $kind, $kind/Old, One/$number, $bound, $value/fixed]" "$folder/frozen-$value-plain.txt"
            grep -Fxq "effects $effects" "$folder/frozen-$value-plain.txt"
            diff -u "$folder/frozen-$value-"{plain,history}.txt
        done
        # One lookup per level with omitted arguments. Branch duplication grows exponentially.
        javap -p -c "$folder/history/build/classes/kotlin/main/query/"*.class > "$folder/frozen.bytecode"
        count=$(grep -c 'IndexKt.annotationDefaults:' "$folder/frozen.bytecode" || true)
        [[ $count == 6 ]] || { echo "Expected 1 + 2 + 3 default lookups, found $count" >&2; exit 1; }
        ;;
esac
