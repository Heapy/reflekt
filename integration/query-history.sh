#!/usr/bin/env bash
# Keep the owner and its query in different files. Kotlin IC may recompile either file alone.
set -euo pipefail
cd "$(dirname "$0")/.."
version=${1:-2.5.0}
[[ "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || exit 2
case ${2:-all} in
    private|nested|strict|proof|invalidated|internal|excluded|strict-private|report|private-excluded|metadata|named|retry|fusion|companion|all) ;;
    *) echo "Unknown edit sequence $2" >&2; exit 2 ;;
esac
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
        ;;
esac
