#!/usr/bin/env bash
# Keep the owner and its query in different files. Kotlin IC may recompile either file alone.
set -euo pipefail
cd "$(dirname "$0")/.."
version=${1:-2.5.0}
[[ "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || exit 2
case ${2:-all} in
    private|nested|header-lookup|strict|proof|invalidated|internal|excluded|strict-private|report|private-excluded|metadata|named|retry|fusion|selection|class-of) ;;
    private-this|companion-hybrid|argument-slots|binary-arguments|unindexed-arguments|multifile|annotation-access|companion|defaults|external-defaults|ordinary-access|unindexed-defaults|history-controls|all) ;;
    *) echo "Unknown edit sequence $2" >&2; exit 2 ;;
esac
# The unindexed dependency history changes the project graph. Run it in its own fixture.
if [[ ${2:-all} == all ]]; then
    integration/query-history.sh "$version" header-lookup
    integration/query-history.sh "$version" multifile
    integration/query-history.sh "$version" unindexed-defaults
    integration/query-history.sh "$version" ordinary-access
    integration/query-history.sh "$version" unindexed-arguments
fi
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
    dsl.set(providers.gradleProperty("useDsl").map(String::toBooleanStrict).orElse(false))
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
    header-lookup)
        # A marker gains an enum default on the superclass of a nested declaration.
        cat > "$src/Trace.kt" <<'KOTLIN'
package api

val events = mutableListOf<String>()
enum class Active { YES; init { events += "base" } }
enum class Early { YES; init { events += "early" } }
enum class Late { YES; init { events += "late" } }
enum class BoundTag { YES; init { events += "bound" } }
enum class ArgumentTag { YES; init { events += "argument" } }
enum class ConstructorTag { YES; init { events += "constructor" } }
enum class CallerTag { YES; init { events += "caller" } }
enum class IncludedTag { YES; init { events += "included" } }
enum class ExcludedTag { YES; init { events += "excluded" } }
annotation class First(val value: Early = Early.YES)
annotation class Last(val value: Late = Late.YES)
KOTLIN
        cat > "$src/Parent.kt" <<'KOTLIN'
package api
@Header open class Parent
KOTLIN
        cat > "$src/Catalog.kt" <<'KOTLIN'
package api
class Catalog(input: CtorInput? = null) {
    class Zebra : Parent()
    companion object
    class Apple
}
KOTLIN
        cat > "$src/Payload.kt" <<'KOTLIN'
package api
@BoundHeader class Payload
@ArgumentHeader class Argument
@ConstructorHeader class CtorInput
@CallerHeader class CallInput
@IncludedHeader class FirstInput
@ExcludedHeader class LastInput
KOTLIN
        change 'val values: List<Payload> = emptyList()
    fun call(value: CallInput?) = value
    fun select(value: FirstInput) = value
    fun select(value: Int) = value'
        echo 'package api; class Choice { fun pick(value: LastInput) = value; fun pick(value: Int) = value }' > "$src/Choice.kt"
        echo 'package api; class Echo { fun echo(value: Argument) = value }' > "$src/Echo.kt"
        # This owner has no index. The JVM enumerates Apple before Zebra.
        cat > "$src/Order.kt" <<'KOTLIN'
package api
@Last interface End
class Order : Base(), End {
    @First private class Zebra
    companion object
    @Last class Apple
}
KOTLIN
        cat > "$src/Query.kt" <<'KOTLIN'
package query
import api.Base
import api.Catalog
import api.Changing
import api.Choice
import api.Echo
import api.Order
import api.events
import kotlin.reflect.KClass
import kotlin.reflect.full.companionObject
import kotlin.reflect.full.declaredMembers
import kotlin.reflect.full.isSuperclassOf

private fun inherits(type: KClass<*>) = Base::class.isSuperclassOf(type)

fun main() {
    val companion = Catalog::class.companionObject
    println("state ${companion?.simpleName} $events")
    events.clear()
    check(Order::class.companionObject == Order.Companion::class)
    println("state excluded $events")
    events.clear()
    check(inherits(Order::class))
    println("state leading $events")
    events.clear()
    val getter = Changing("reader")::values.getter
    check(getter.name == "<get-values>" && events.isEmpty())
    check(getter.parameters.isEmpty())
    println("state bound $events")
    events.clear()
    check(Echo::class.declaredMembers.single().name == "echo")
    println("state argument $events")
    events.clear()
    check(::Catalog.parameters.single().annotations.isEmpty())
    check(Changing("method")::call.call(null) == null)
    println("state callers $events")
    events.clear()
    check(Changing::class.members.count { it.name == "select" } == 2)
    check(Choice::class.members.count { it.name == "pick" } == 2)
    println("state overloads $events")
}
KOTLIN
        local_headers='package api; annotation class BoundHeader; annotation class ArgumentHeader; annotation class ConstructorHeader; annotation class CallerHeader; annotation class IncludedHeader; annotation class ExcludedHeader'
        echo "$local_headers" > "$src/Types.kt"
        echo 'package api; annotation class Header' > "$src/Header.kt"
        compile cold :history:clean
        grep -Fxq 'state Companion []' "$folder/cold.txt"
        grep -Fxq 'state excluded [early]' "$folder/cold.txt"
        grep -Fxq 'state leading []' "$folder/cold.txt"
        grep -Fxq 'state bound []' "$folder/cold.txt"
        grep -Fxq 'state argument []' "$folder/cold.txt"
        grep -Fxq 'state callers []' "$folder/cold.txt"
        grep -Fxq 'state overloads []' "$folder/cold.txt"
        echo 'package api; annotation class Header(val value: Active = Active.YES)' > "$src/Header.kt"
        cat > "$src/Types.kt" <<'KOTLIN'
package api
annotation class BoundHeader(val value: BoundTag = BoundTag.YES)
annotation class ArgumentHeader(val value: ArgumentTag = ArgumentTag.YES)
annotation class ConstructorHeader(val value: ConstructorTag = ConstructorTag.YES)
annotation class CallerHeader(val value: CallerTag = CallerTag.YES)
annotation class IncludedHeader(val value: IncludedTag = IncludedTag.YES)
annotation class ExcludedHeader(val value: ExcludedTag = ExcludedTag.YES)
KOTLIN
        compile introduced
        compile fresh :history:clean
        grep -Fxq 'state Companion [base]' "$folder/fresh.txt"
        grep -Fxq 'state excluded [early]' "$folder/fresh.txt"
        grep -Fxq 'state leading []' "$folder/fresh.txt"
        grep -Fxq 'state bound [bound]' "$folder/fresh.txt"
        grep -Fxq 'state callers [constructor, caller]' "$folder/fresh.txt"
        grep -Fxq 'state overloads [included, excluded]' "$folder/fresh.txt"
        if [[ "$version" == 2.4.* ]]; then
            grep -Fxq 'state argument [argument]' "$folder/fresh.txt"
        else
            grep -Fxq 'state argument []' "$folder/fresh.txt"
        fi
        diff -u "$folder/"{fresh,introduced}.txt
        echo '// Edit only the call site.' >> "$src/Query.kt"
        compile reread
        assert_recompiled Query
        diff -u "$folder/"{fresh,reread}.txt
        echo "$local_headers" > "$src/Types.kt"
        echo 'package api; annotation class Header' > "$src/Header.kt"
        compile removed
        diff -u "$folder/"{cold,removed}.txt
        bytecode removed
        if grep -Fq 'api/Order$Zebra' "$folder/removed.bytecode"; then exit 1; fi
        # Retire the private reader and move the interface before the same JVM superclass.
        echo 'package api; @Last interface End; class Order : End, Base() { companion object }' > "$src/Order.kt"
        compile retired
        assert_recompiled Order Query
        grep -Fxq 'state excluded []' "$folder/retired.txt"
        grep -Fxq 'state leading [late]' "$folder/retired.txt"
        compile retired-clean :history:clean
        diff -u "$folder/"{retired,retired-clean}.txt
        ;;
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
        cat > "$src/Model.kt" <<'KOTLIN'
package api
class Model(val n: Int)
open class Parent { fun inherited() = 0 }
class Excluded(val code: Int) : Parent() { fun visible(n: Int) = code + n }
KOTLIN
        # An immediate .name can fold before the JVM creates a reference class.
        query 'listOf(
            Model::class.members.single { it.name == "n" }.name,
            Excluded::class.members.single { it.name == "visible" }.name,
            Excluded::class.members.single { it.name == "inherited" }.name,
            Excluded::class.members.single { it.name == "code" }.name,
            Excluded::class.constructors.single().name,
        )'
        check_edit fused
        grep -Fxq 'state [n, visible, inherited, code, <init>]' "$folder/fused-edited.txt"
        bytecode fused
        grep -q 'indexedSingleMember:' "$folder/fused.bytecode"
        if grep -q 'iterator:' "$folder/fused.bytecode"; then exit 1; fi
        compile unfused -PdisabledOptimizations=MEMBER_LOOKUP_FUSION
        diff -u "$folder/fused-edited.txt" "$folder/unfused.txt"
        bytecode unfused
        grep -q 'iterator:' "$folder/unfused.bytecode"
        ;;&
    selection|all)
        # A reified sibling prevents complete enumeration. A unique literal name still has a direct answer.
        cat > "$src/Query.kt" <<'KOTLIN'
package query
class Plain {
    inline fun <reified T> hidden(): T? = null
    fun hidden(i: Int) = i
    fun ok() = 42
}
class Excluded {
    inline fun <reified T> hidden(): T? = null
    val value = 42
}
fun included() = Plain::class.members.single { it.name == "ok" }
fun excluded() = Excluded::class.members.single { "value" == it.name }
fun main() {
    check(Thread.currentThread().contextClassLoader.getResource("kotlin/reflect/full/KClasses.class") == null)
    println("state " + listOf(included().name, excluded().name))
}
KOTLIN
        compile selection :history:clean -Pmode=STRICT
        grep -Fxq 'state [ok, value]' "$folder/selection.txt"
        for pass in MEMBER_LOOKUP_FUSION QUERY_SPECIALIZATION all; do
            compile "selection-$pass" -Pmode=STRICT -PdisabledOptimizations="$pass"
            diff -u "$folder/selection.txt" "$folder/selection-$pass.txt"
        done
        compile selection-report -Pmode=REPORT -PdisabledOptimizations=all --info
        diff -u "$folder/selection.txt" "$folder/selection-report.txt"
        grep -Fq 'Reflekt compilation report: calls=6 constants=0 direct=2 standard=4 indexed=0 fallback=0 unsupported=0 ' \
            "$folder/selection-report.log"
        if grep -Fq 'Reflekt REPORT:' "$folder/selection-report.log"; then exit 1; fi
        # A matching unsupported overload or an effectful predicate still needs a complete collection.
        cat >> "$src/Query.kt" <<'KOTLIN'
fun duplicate() = Plain::class.members.single { it.name == "hidden" }
fun effect() = Plain::class.members.single { println(it.name); it.name == "ok" }
KOTLIN
        log="$folder/selection-negative.log"
        if ./gradlew -p "$folder" -Pcompiler="$version" -Pmode=STRICT -PdisabledOptimizations=all \
            --console=plain --no-build-cache :history:compileKotlin >"$log" 2>&1; then exit 1; fi
        python3 integration/mode_diagnostics.py "$log" --query STRICT --expect members:17:32 members:18:29
        ;;&
    class-of|all)
        # Exact DSL literals must have the same provider-free selection as Kotlin class literals.
        cat > "$src/Query.kt" <<'KOTLIN'
package query
import io.heapy.reflekt.Reflekt

class Ready {
    fun ok() = 42
    fun match() = 1
    fun match(value: Int) = value
}
class Plain {
    inline fun <reified T> hidden(): T? = null
    fun ok() = 24
}
class Excluded {
    inline fun <reified T> hidden(): T? = null
    val value = 5
}
private fun actions() = listOf(
    Reflekt.classOf<Ready>().constructors.single().name,
    Reflekt.classOf<Ready>().members.single { it.name == "ok" }.name,
    Reflekt.classOf<Plain>().members.single { it.name == "ok" }.name,
    Reflekt.classOf<Excluded>().members.single { "value" == it.name }.name,
    try { Reflekt.classOf<Ready>().members.single { it.name == "absent" }.name }
    catch (_: NoSuchElementException) { "absent" },
    try { Reflekt.classOf<Ready>().members.single { it.name == "match" }.name }
    catch (_: IllegalArgumentException) { "duplicate" },
)
fun main() {
    check(Thread.currentThread().contextClassLoader.getResource("kotlin/reflect/full/KClasses.class") == null)
    println("state " + actions())
}
KOTLIN
        for pass in default MEMBER_LOOKUP_FUSION QUERY_SPECIALIZATION all; do
            flags=(-PuseDsl=true)
            if [[ "$pass" != default ]]; then flags+=("-PdisabledOptimizations=$pass"); fi
            compile "class-of-$pass" -Pmode=STRICT "${flags[@]}"
            grep -Fxq 'state [<init>, ok, ok, value, absent, duplicate]' "$folder/class-of-$pass.txt"
        done
        compile class-of-hybrid -PuseDsl=true
        diff -u "$folder/class-of-default.txt" "$folder/class-of-hybrid.txt"
        compile class-of-report -Pmode=REPORT -PuseDsl=true --info
        diff -u "$folder/class-of-default.txt" "$folder/class-of-report.txt"
        grep -Fq 'Reflekt compilation report: calls=23 constants=0 direct=8 standard=15 indexed=0 fallback=0 unsupported=0 '             "$folder/class-of-report.log"
        if grep -Fq 'Reflekt REPORT:' "$folder/class-of-report.log"; then exit 1; fi
        # A computed receiver must still run once, including when it throws.
        cat > "$src/Query.kt" <<'KOTLIN'
package query
import io.heapy.reflekt.Reflekt

class Outer { fun ok() = 42 }
private val events = mutableListOf<String>()
private fun owner(label: String): Reflekt {
    events += label
    if (label == "throw") error(label)
    return Reflekt
}
fun main() {
    val first = owner("first").classOf<Outer>().members.single { it.name == "ok" }.name
    val second = owner("second").classOf<Outer>().constructors.single().name
    val failed = try { owner("throw").classOf<Outer>().members.single { it.name == "ok" }.name }
        catch (e: IllegalStateException) { e.message }
    println("state $first $second $failed $events")
}
KOTLIN
        compile class-of-effects -PuseDsl=true
        grep -Fxq 'state ok <init> throw [first, second, throw]' "$folder/class-of-effects.txt"
        compile class-of-disabled -PuseDsl=true -PdisabledOptimizations=all
        diff -u "$folder/class-of-effects.txt" "$folder/class-of-disabled.txt"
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
    private-this|companion-hybrid|argument-slots|binary-arguments|unindexed-arguments|multifile|annotation-access|companion|defaults|external-defaults|ordinary-access|unindexed-defaults|history-controls|all)
        # Fresh Reflekt and plain Full compile the exact same sources in their own output trees.
        # Neither clean task can reset the IC history that the next edit will use.
        echo 'include("fresh", "plain")' >> "$folder/settings.gradle.kts"
        mkdir -p "$folder/fresh" "$folder/plain"
        # Provider names include the Kotlin module. Match it so every generated class is comparable.
        echo 'kotlin.compilerOptions.moduleName.set("history")' >> "$folder/history/build.gradle.kts"
        if [[ ${2:-all} == multifile ]]; then
            echo 'reflekt { indexIncludes.set(setOf("query.*")) }' >> "$folder/history/build.gradle.kts"
        fi
        cat "$folder/history/build.gradle.kts" integration/query-history-classes.gradle.kts > "$folder/fresh/build.gradle.kts"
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
    argument-slots|all)
        # Two JVM descriptors change under fixed Kotlin types. The row component changes
        # under a fixed Object[] descriptor, including through the method's second bound.
        cat > "$src/Query.kt" <<'KOTLIN'
package query
class Plain : api.Model<String, Int, api.Row>()
fun main() {
    val child = Plain()
    val members = Plain::class.members
    fun invoke(name: String, value: Any?): Any? {
        val fn = members.single { it.name == name }
        return try {
            fn.callBy(mapOf(fn.parameters.first() to child, fn.parameters.last() to value))
        } catch (_: IllegalArgumentException) {
            "rejected"
        }
    }
    val rows = members.single { it.name == "rows" }
    val component = (rows.returnType.classifier as kotlin.reflect.KClass<*>).java.typeName
    val empty = rows.callBy(mapOf(rows.parameters.first() to child))!!.javaClass.typeName
    val values = listOf(invoke("array", arrayOf<Any>("x")), invoke("array", arrayOf<CharSequence>("y")),
        invoke("number", null), invoke("number", 3.toShort()), child.defaults, component, empty)
    println("state " + System.getProperty("lane", "ic") + " " + values)
}
KOTLIN
        slot_parent() {
            cat > "$src/Model.kt" <<KOTLIN
package api
typealias Row = Array<$3>
open class Model<E : $1, N : $2, B> {
    var defaults = 0
    fun array(prefix: Int = ++defaults, entries: Array<E>?) = prefix.toString() + "/" + entries?.size
    fun number(prefix: Int = ++defaults, input: N) = prefix.toString() + "/" + input
    fun <T : B, U : T> rows(vararg values: U) = values
}
KOTLIN
        }
        boxed='[1/1, 2/1, 3/null, rejected, 3, java.lang.String[][], java.lang.String[][]]'
        primitive='[rejected, 1/1, rejected, 2/3, 2, java.lang.CharSequence[][][], java.lang.CharSequence[][][]]'
        slot_parent Any 'Int?' String
        cross_check slots-base "$boxed" clean -PdisabledOptimizations=all
        echo '// Only the child recompiles.' >> "$src/Query.kt"
        cross_check slots-reread "$boxed" Query -PdisabledOptimizations=all
        slot_parent CharSequence Int 'Array<CharSequence>'
        cross_check slots-changed "$primitive" 'Model Query' -PdisabledOptimizations=all
        slot_parent Any 'Int?' String
        cross_check slots-restored "$boxed" 'Model Query' -PdisabledOptimizations=all
        ;;&
    multifile)
        cp "$folder"/multifile/*.kt "$src/"
        expected='[8, 42, title, changed, 1, 2, left, right]'
        cross_check multifile-source "$expected" clean
        echo '// Only the client recompiles and sees binary package parts.' >> "$src/Query.kt"
        cross_check multifile-binary "$expected" Query

        # Standard call() stays untouched. An explicit DSL key still needs to match its generated entry.
        cp "$folder/multifile/explicit/Query.kt" "$src/"
        for module in history fresh; do
            cat >> "$folder/$module/build.gradle.kts" <<'GRADLE'
reflekt {
    dsl.set(true)
    rewriteReflection.set(false)
    indexIncludes.set(setOf("query.answer", "query.label"))
}
GRADLE
        done
        check_edit multifile-explicit
        grep -Fxq 'state ic [42, 42, 14]' "$folder/multifile-explicit-initial.txt"
        ./gradlew -p "$folder" -Pcompiler="$version" --no-build-cache --console=plain \
            :fresh:clean :fresh:run :fresh:compareClasses > "$folder/multifile-explicit-oracle.log" 2>&1 ||
            { tail -50 "$folder/multifile-explicit-oracle.log"; exit 1; }
        grep -Fxq 'state fresh [42, 42, 14]' "$folder/multifile-explicit-oracle.log"
        ;;
    private-this|history-controls|all)
        # A covariant use of the contravariant T restricts secret to this receiver.
        cat > "$src/Query.kt" <<'KOTLIN'
package query
import api.*
import kotlin.reflect.full.*
fun main() {
    val names = Excluded::class.memberProperties.map { it.name }.sorted()
    println("state " + System.getProperty("lane", "ic") + " " + names)
}
KOTLIN
        for phase in base hidden reread restored; do
            dirty="Model Query" expected='[value]' member=''
            if [[ $phase == base ]]; then dirty=clean; fi
            if [[ $phase == hidden || $phase == reread ]]; then
                member='private val secret: T? = null' expected='[secret, value]'
            fi
            if [[ $phase == reread ]]; then
                echo '// Reload the class from the binary directory.' >> "$src/Query.kt"
                dirty=Query
            else
                echo "package api; class Excluded<in T>(val value: Int) { $member }" > "$src/Model.kt"
            fi
            cross_check "private-this-$phase" "$expected" "$dirty" -Pfull=true
        done
        ;;&
    companion-hybrid|history-controls|all)
        # Only the owner has an index entry. A public instance must be read directly.
        cat > "$src/Query.kt" <<'KOTLIN'
package query
import api.*
import kotlin.reflect.full.*
fun main() {
    val lane = System.getProperty("lane", "ic")
    val value = try {
        Model::class.companionObjectInstance?.javaClass?.simpleName
    } catch (e: UnsupportedOperationException) {
        check(lane != "plain")
        "unavailable"
    } catch (e: IllegalAccessException) {
        check(lane == "plain")
        "unavailable"
    }
    println("state $lane $value")
}
KOTLIN
        for phase in base internal internal-reread exposed hidden reread restored; do
            visibility=public expected=Named dirty="Model Query"
            if [[ $phase == base ]]; then dirty=clean; fi
            if [[ $phase == hidden || $phase == reread ]]; then
                visibility=private expected=unavailable
            fi
            if [[ $phase == internal* ]]; then visibility=internal; fi
            if [[ $phase == *reread ]]; then
                echo '// No declaration participates in this round.' >> "$src/Query.kt"
                dirty=Query
            else
                echo "package api; class Model { $visibility companion object Named }" > "$src/Model.kt"
            fi
            cross_check "companion-hybrid-$phase" "$expected" "$dirty"
        done
        ;;&
    annotation-access|history-controls|all)
        cat > "$src/Query.kt" <<'KOTLIN'
package query
import api.*

class Inheritor : AnnotatedParent()

private fun read(values: List<Annotation>): String {
    val ref = values.filterIsInstance<Ref>().single()
    val defaults = values.filterIsInstance<secret.Token>().single()
    check(defaults.type == defaults.list.single() && defaults.type == defaults.nested.types.single())
    check(defaults.type == defaults.repeated.single().types.single())
    val explicit = ref.type.java.simpleName == "String"
    check(defaults.type.java.simpleName == if (explicit) "String" else "PrivateValue")
    val expected = if (explicit) emptyList() else listOf(secret.Color.DARK)
    check(defaults.nested.colors.toList() == expected && defaults.repeated.single().colors.toList() == expected)
    check(ref.type == ref.values.single() && ref.type == ref.other.types.single())
    return ref.type.java.simpleName
}

fun main() {
    check(readNested(WithNestedMarker::class.annotations) == "Vault")
    check(readNested(Model::class.annotations) == "Vault")
    check(Inheritor().readToken(42) == 42)
    val observed = listOf(read(Model::class.annotations), read(Excluded::class.annotations),
        read(Container.Child::class.annotations), read(PublicOnly::class.annotations))
    println("state " + System.getProperty("lane", "ic") + " " + observed.joinToString("/"))
}
KOTLIN
        for phase in base query changed restored public hidden; do
            token=Hidden visibility=private dirty="Model Query"
            if [[ $phase == base ]]; then
                cat > "$src/Tokens.kt" <<'KOTLIN'
package secret
import kotlin.reflect.KClass
private class PrivateValue { companion object { init { error("default initialized") } } }
enum class Color { DARK }
annotation class Box(val types: Array<KClass<*>>, val colors: Array<Color> = [Color.DARK])
annotation class Token(
    val type: KClass<*> = PrivateValue::class,
    val list: Array<KClass<*>> = [PrivateValue::class],
    val nested: Box = Box([PrivateValue::class]),
    val repeated: Array<Box> = [Box([PrivateValue::class])],
)
KOTLIN
            fi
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
@secret.Token
@Ref($token::class, [$token::class], Nested([$token::class]))
class Excluded { companion object { init { error("annotated owner initialized") } } }

@secret.Token
@Ref($token::class, [$token::class], Nested([$token::class]))
@Vault.Marker
class Model

class Container {
    private class Inside
    @secret.Token
    @Ref(Inside::class, [Inside::class], Nested([Inside::class]))
    class Child
}

private class Vault {
    companion object { init { error("annotation owner initialized") } }
    annotation class Marker(val token: KClass<*> = Vault::class)
}
open class AnnotatedParent {
    @Vault.Marker open fun annotated() = 0
    open fun readToken(
        @secret.Token @Ref($token::class, [$token::class], Nested([$token::class])) value: Int,
    ) = value
}
@Vault.Marker class WithNestedMarker
fun readNested(values: List<Annotation>) = values.filterIsInstance<Vault.Marker>().single().token.java.simpleName

@secret.Token(String::class, [String::class], secret.Box([String::class], []), [secret.Box([String::class], [])])
@Ref(String::class, [String::class], Nested([String::class]))
class PublicOnly
KOTLIN
            fi
            cross_check "access-$phase" "$token/$token/Inside/String" "$dirty" -Pmode=STRICT
            bytecode "access-$phase"
            classes="$folder/history/build/classes/kotlin/main"
            if grep -aFlR 'secret/PrivateValue' "$classes/api" "$classes/query"; then
                echo "A generated class leaked a private default from another package" >&2
                exit 1
            fi
            if [[ $visibility == private ]] && LC_ALL=C grep -aFlR "api/$token" "$classes/query"; then
                echo "An inherited member leaked its declaring file's private token" >&2
                exit 1
            fi
            if grep -aFlR 'api/Vault' "$classes/query"; then
                echo "A private annotation owner escaped into the query" >&2
                exit 1
            fi
            accessors=("$folder"/history/build/classes/kotlin/main/api/ReflektAnnotations_*.class)
            count=0
            for accessor in "${accessors[@]}"; do
                [[ "$accessor" != *'$'* ]] || continue
                javap -v "$accessor" > "$folder/access-$phase-$count.holder"
                grep -Eq '^  flags: .*ACC_SYNTHETIC' "$folder/access-$phase-$count.holder"
                count=$((count + 1))
            done
            if [[ $phase == public ]]; then
                test "$count" = 2
                grep -q 'class api/Hidden' "$folder/access-$phase.bytecode"
            else
                test "$count" = 3
                ! grep -q 'class api/Hidden' "$folder/access-$phase.bytecode" || exit 1
            fi
            if grep -Eq 'class api/(Changed|Container[$]Inside)' "$folder/access-$phase.bytecode"; then
                echo "A private class reference escaped into the query" >&2
                exit 1
            fi
        done
        for visibility in public private; do
            sed -E "s/^(private|public) class PrivateValue/$visibility class PrivateValue/" \
                "$src/Tokens.kt" > "$folder/Tokens.tmp"
            mv "$folder/Tokens.tmp" "$src/Tokens.kt"
            cross_check "access-default-$visibility" 'Hidden/Hidden/Inside/String' 'Tokens Model Query' -Pmode=STRICT
            expected=0
            if [[ "$visibility" == private ]]; then expected=1; fi
            holders=$(find "$classes/secret" -name 'ReflektAnnotations_*.class' | awk '!/\$/ {n++} END {print n+0}')
            test "$holders" -eq "$expected"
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
        for phase in base internal internal-reread exposed hidden reread restored; do
            tag=visibility-$phase
            visibility=public expected=Named/Named dirty="Model Query"
            if [[ $phase == base ]]; then dirty=clean; fi
            if [[ $phase == hidden || $phase == reread ]]; then
                visibility=private expected=Named/java.lang.IllegalAccessException/null
            fi
            if [[ $phase == internal* ]]; then visibility=internal; fi
            if [[ $phase == *reread ]]; then
                echo "// Read the $visibility companion from the previous class file." >> "$src/Query.kt"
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

        # The empty array hides the default. Only the transitive annotation signature changes.
        cat > "$src/Packet.kt" <<'KOTLIN'
package api
val initializations = mutableListOf<String>()
enum class Gate { READY; init { initializations += "gate" } }
annotation class Packet(val items: Array<Carrier> = [Carrier()])
KOTLIN
        echo 'package api; annotation class Carrier(val entry: Leaf = Leaf())' > "$src/Carrier.kt"
        cat > "$src/Changing.kt" <<'KOTLIN'
package api
@Packet([]) class Changing
@Packet([]) class UnindexedPacket
KOTLIN
        cat > "$src/Query.kt" <<'KOTLIN'
package query
import api.*
fun main() {
    check(initializations.isEmpty())
    val indexed = Changing::class.annotations.single() as Packet
    val direct = UnindexedPacket::class.annotations.single() as Packet
    val result = listOf(indexed.items.size, direct.items.size, initializations)
    println("state " + System.getProperty("lane", "ic") + " " + result)
}
KOTLIN
        for phase in base added restored; do
            dirty="Leaf Carrier Changing Query" parameter="n: Int = 0" events="[]"
            if [[ $phase == base ]]; then dirty=clean; fi
            if [[ $phase == added ]]; then parameter="gate: Gate = Gate.READY" events="[gate]"; fi
            echo "package api; annotation class Leaf(val $parameter)" > "$src/Leaf.kt"
            cross_check "enum-array-$phase" "[0, 0, $events]" "$dirty" -Pmode=STRICT
        done
        ;;&
    unindexed-defaults|unindexed-arguments|ordinary-access)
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
            if [[ ${2:-all} != unindexed-defaults ]]; then continue; fi
            if [[ $lane == plain ]]; then
                echo 'kotlin.sourceSets.main { kotlin.exclude("Provider.kt") }' >> "$folder/$lane/build.gradle.kts"
            else
                echo 'application { mainClass = "query.ProviderKt" }' >> "$folder/$lane/build.gradle.kts"
            fi
        done
        ;;&
    ordinary-access)
        # A plain JAR cannot supply an accessor for a private literal used by its annotation default.
        # Kotlin can use a Java package-private type in its package. A generated query in another package cannot.
        mkdir -p "$folder/ordinary/src/main/java/api"
        cat > "$folder/ordinary/src/main/java/api/JavaHidden.java" <<'JAVA'
package api;
class JavaHidden {
    static { if (true) throw new IllegalStateException("initialized!"); }
    public static class Nested {}
}
JAVA
        cat >> "$folder/cleanOrdinary/build.gradle.kts" <<'GRADLE'
sourceSets.main { java.srcDir("../ordinary/src/main/java") }
kotlin.sourceSets.main { kotlin.srcDir("../ordinary/src/main/java") }
GRADLE
        cat > "$library/Foreign.kt" <<'KOTLIN'
package api
import kotlin.reflect.KClass
annotation class Foreign(val type: KClass<*> = JavaHidden::class)
@Foreign(JavaHidden::class) class PreHidden
@Foreign(Array<String>::class) class PreArray
KOTLIN
        cat > "$src/Changing.kt" <<'KOTLIN'
package api
import kotlin.reflect.KClass
annotation class JavaTag(val type: KClass<*>)
annotation class LocalTag(val type: KClass<*> = JavaHidden::class)
@JavaTag(JavaHidden::class) @LocalTag class Changing
@JavaTag(JavaHidden::class) @LocalTag class JavaLiteral
@JavaTag(JavaHidden.Nested::class) class JavaNested
KOTLIN
        cat > "$src/Model.kt" <<'KOTLIN'
package api
import external.Token
@Token class Model
@Token class Excluded
@Token(Array<String>::class, [Array<String>::class], external.Box([Array<String>::class])) class ExplicitArray
KOTLIN
        cat > "$src/Catalog.kt" <<'KOTLIN'
package api
import external.*
private class Local
annotation class Catalog(
    val own: kotlin.reflect.KClass<*> = Local::class,
    val entries: Array<Token> = [Token()],
)
@Catalog class Wrapped
@Catalog(entries = [Token(String::class, [String::class], Box([String::class]))]) class Safe
KOTLIN
        cat > "$src/Query.kt" <<'KOTLIN'
package query
import api.*
import external.Token
private fun read(tag: Token): String {
    val type = tag.type
    check(tag.types.single() == type && tag.wrapped.types.single() == type)
    check(tag.matrix.type.java.typeName == "java.lang.String[]")
    val names = tag.matrix.rows.flatMap { it.types.asList() }.map { it.java.typeName }
    check(names == listOf("java.lang.String[][]", "int[]", "int[][]", "java.lang.Integer[]"))
    return type.simpleName!!
}
fun main() {
    val a = Model::class.annotations.single() as Token
    val b = Excluded::class.annotations.single() as Token
    val c = Wrapped::class.annotations.single() as Catalog
    val d = Safe::class.annotations.single() as Catalog
    val e = ExplicitArray::class.annotations.single() as Token
    check(e.type == Array<String>::class && e.types.single() == e.type && e.wrapped.types.single() == e.type)
    check(c.own == d.own && d.own.simpleName == "Local")
    javaTags(Changing::class.annotations)
    javaTags(JavaLiteral::class.annotations)
    check((JavaNested::class.annotations.single() as JavaTag).type.java.simpleName == "Nested")
    check((Plain::class.annotations.single() as Foreign).type.java.simpleName == "JavaHidden")
    check((ForeignLiteral::class.annotations.single() as Foreign).type.java.simpleName == "JavaHidden")
    check((ForeignSafe::class.annotations.single() as Foreign).type == String::class)
    check((PreHidden::class.annotations.single() as Foreign).type.java.simpleName == "JavaHidden")
    check((PreArray::class.annotations.single() as Foreign).type == Array<String>::class)
    val names = listOf(read(a), read(b), read(c.entries.single()), read(d.entries.single()))
    println("state " + System.getProperty("lane", "ic") + " " + names)
}
@Foreign class Plain
@Foreign class ForeignLiteral
@Foreign(String::class) class ForeignSafe
private fun javaTags(tags: List<Annotation>) {
    val type = tags.filterIsInstance<JavaTag>().single().type
    check(type.java.simpleName == "JavaHidden" && tags.filterIsInstance<LocalTag>().single().type == type)
}
KOTLIN
        dependency_sites=(annotations:23:25 annotations:24:34 annotations:26:29 annotations:27:28)
        expected_sites=(annotations:13:26 annotations:14:29 annotations:15:28 "${dependency_sites[@]}")
        for phase in base reread visible restored; do
            tag=ordinary-access-$phase
            visibility=private dirty='Catalog Model Query'
            if [[ $phase == base ]]; then dirty=clean; fi
            if [[ $phase == visible ]]; then visibility=public; fi
            if [[ $phase == reread ]]; then
                echo '// Read the compiled annotation and both owners.' >> "$src/Query.kt"
                dirty=Query
            else
                cat > "$library/Token.kt" <<KOTLIN
package external
import kotlin.reflect.KClass
$visibility class Hidden { companion object { init { error("class initialized") } } }
annotation class Box(val types: Array<KClass<*>>)
annotation class Matrix(val type: KClass<*>, val rows: Array<Box>)
annotation class Token(
    val type: KClass<*> = Hidden::class,
    val types: Array<KClass<*>> = [Hidden::class],
    val wrapped: Box = Box([Hidden::class]),
    val matrix: Matrix = Matrix(
        rows = [Box([Array<Array<String>>::class, IntArray::class]), Box([Array<IntArray>::class, Array<Int>::class])],
        type = Array<String>::class,
    ),
)
KOTLIN
            fi
            cross_check "$tag" "[Hidden, Hidden, Hidden, String]" "$dirty" -Pmode=REPORT -Pfull=true --info
            token="$folder/ordinary/build/classes/kotlin/main/external/Token.class"
            if [[ $phase == base ]]; then cp "$token" "$folder/before.class"; fi
            cmp "$token" "$folder/before.class"
            for log in "$folder/$tag.log" "$folder/$tag-oracle.log"; do
                if [[ $visibility == private ]]; then
                    python3 integration/mode_diagnostics.py "$log" --query REPORT --expect "${expected_sites[@]}"
                else
                    python3 integration/mode_diagnostics.py "$log" --query REPORT --expect "${dependency_sites[@]}"
                fi
            done
            if grep -aFlR 'api/JavaHidden' "$folder/history/build/classes/kotlin/main/query"; then
                echo "A package-private Java class escaped into the query package" >&2
                exit 1
            fi
            if [[ $visibility == private ]] &&
                grep -aFlR 'external/Hidden' "$folder/history/build/classes/kotlin/main"; then
                echo "A private dependency type escaped into the consumer" >&2
                exit 1
            fi
        done
        log="$folder/no-reader-strict.log"
        if ./gradlew -p "$folder" -Pcompiler="$version" -Pmode=STRICT --no-build-cache --console=plain \
            :history:compileKotlin >"$log" 2>&1; then exit 1; fi
        python3 integration/mode_diagnostics.py "$log" --query STRICT --expect "${expected_sites[@]}"
        ;;
    unindexed-defaults)
        # The reader stays in the library. Neither owner nor query mentions Inner in its source.
        cat > "$library/Outer.kt" <<'KOTLIN'
package external
import kotlin.reflect.KClass
annotation class Outer(
    val inner: Inner = Inner(),
    val raw: KClass<*> = Array::class,
    val columns: Array<KClass<*>> = [
        Array::class, Array<Array<Any>>::class, Array<Array<String>>::class, Array<IntArray>::class,
    ],
)
annotation class Leaf(val side: String, val left: Outer = Outer(), val right: Outer = Outer())
annotation class Branch(val left: Leaf = Leaf("left"), val right: Leaf = Leaf("right"))
annotation class Envelope(val entries: Array<Branch> = [Branch(), Branch()])
fun read(tags: List<Annotation>): String {
    val outer = tags.single() as Outer
    check(outer.raw.java.typeName == "java.lang.Object[]")
    check(outer.columns.map { it.java.typeName } == listOf(
        "java.lang.Object[]", "java.lang.Object[][]", "java.lang.String[][]", "int[][]",
    ))
    return outer.inner.value
}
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
    binary-arguments|unindexed-arguments|history-controls|all)
        arguments="$folder/binary-arguments"
        cp "$arguments/Inherited.kt" "${library:-$src}/"
        cp "$arguments/Query.kt" "$src/"
        cat >> "$src/Query.kt" <<'KOTLIN'

fun main() = println("state " + System.getProperty("lane", "ic") + " " + binaryArguments())
KOTLIN
        # In a separate library vary only the producer, leaving the consumer on its normal mode.
        producers=(history fresh plain)
        if [[ -n ${library:-} ]]; then producers=(ordinary cleanOrdinary); fi
        for project in "${producers[@]}"; do
            cat >> "$folder/$project/build.gradle.kts" <<'GRADLE'
providers.gradleProperty("annotationJvmDefault").orNull?.let {
    kotlin.compilerOptions.jvmDefault.set(org.jetbrains.kotlin.gradle.dsl.JvmDefaultMode.valueOf(it))
}
GRADLE
        done
        for mode in NO_COMPATIBILITY DISABLE ENABLE; do
            option="-PannotationJvmDefault=$mode"
            result=$(python3 integration/binary_arguments.py "$version" "$mode")
            cross_check "array-$mode" "$result" clean "$option"
            owner=Contract
            if [[ $mode != NO_COMPATIBILITY ]]; then owner='Contract$DefaultImpls'; fi
            javap -p "$folder/${producers[0]}/build/classes/kotlin/main/literals/$owner.class" > "$folder/array-$mode.methods"
            grep -Fq 'getMarker$annotations();' "$folder/array-$mode.methods"
            grep -Fq 'getLabel$annotations(java.lang.String);' "$folder/array-$mode.methods"
            grep -Fq 'getLabel$annotations(int);' "$folder/array-$mode.methods"
            echo '// Only the fake overrides are rebuilt.' >> "$src/Query.kt"
            cross_check "array-$mode-reread" "$result" Query "$option"
        done
        if [[ $version == 2.4.* && -z ${library:-} ]]; then
            # A build tool may load a newer stdlib. Full and the DevKit target remain on 2.4.
            cat >> "$folder/fresh/build.gradle.kts" <<'GRADLE'
if (providers.gradleProperty("newerHost").isPresent) {
    configurations.named("kotlinBuildToolsApiClasspath") {
        resolutionStrategy.force("org.jetbrains.kotlin:kotlin-stdlib:2.5.0")
    }
}
GRADLE
            ./gradlew -p "$folder" -Pcompiler="$version" --no-build-cache --console=plain "$option" \
                -PnewerHost :fresh:clean :fresh:run :fresh:compareClasses >"$folder/host-stdlib.log" 2>&1 ||
                { tail -50 "$folder/host-stdlib.log"; exit 1; }
            grep -Fxq "state fresh $result" "$folder/host-stdlib.log"
            reports=("$folder"/build/reports/kotlin-build/*.txt)
            grep 'Kotlin compiler classpath: ' "${reports[${#reports[@]}-1]}" | grep -F 'kotlin-stdlib-2.5.0.jar' >/dev/null
        fi
        ;;&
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
        # These two files have the same basename and package, and share their annotation type.
        # Neither file owns a top-level class. Their JVM file-part names must disambiguate them.
        for part in Default Twin; do
            mkdir -p "$folder/outer/src/main/kotlin/$part"
            cat > "$folder/outer/src/main/kotlin/$part/Query.kt" <<KOTLIN
@file:JvmName("Query$part")
package external
inline fun inline$part(transform: (String) -> String) =
    transform((Owner$part::class.annotations.single() as Text).target)
KOTLIN
        done
        cat > "$folder/outer/src/main/kotlin/Outer.kt" <<'KOTLIN'
package external
@PublishedApi @Text internal class OwnerDefault
@PublishedApi @Text internal class OwnerTwin
@Text private class PrivateOwner
fun privateDefault(): String = (PrivateOwner::class.annotations.single() as Text).target

private class LocalSecret { companion object { init { error("excluded token initialized") } } }
annotation class Opaque(val value: kotlin.reflect.KClass<*> = Array<LocalSecret>::class)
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
        echo 'reflekt.indexIncludes.set(setOf("query.Indexed", "typed.Indexed", "typed.MixedIndexed", "typed.Partial", "access.Indexed"))' \
            >> "$folder/history/build.gradle.kts"
        echo 'reflekt.indexIncludes.add("shown.Indexed")' >> "$folder/history/build.gradle.kts"
        cp integration/annotation-text/Shown.kt "$src/"
        cat > "$src/Access.kt" <<'KOTLIN'
package access
import external.*
@Token @Opaque class Indexed
@Token @Opaque class Literal
fun probe(): String {
    val first = Indexed::class.annotations
    val second = Literal::class.annotations
    val token = first.filterIsInstance<Token>().single()
    check(token == second.filterIsInstance<Token>().single())
    check(token.many.single().java.componentType == token.one.java && token.wrapped.many.single() == token.one)
    check(token.nested.single().many.single() == token.one)
    val opaque = first.filterIsInstance<Opaque>().single()
    check(opaque == second.filterIsInstance<Opaque>().single())
    return token.one.simpleName + "/" + opaque.value.java.componentType.simpleName
}
KOTLIN
        cat > "$src/Typed.kt" <<'KOTLIN'
package typed
import external.*
import kotlin.reflect.KClass

enum class Mark { LEFT, RIGHT }
annotation class Spelling(
    val signed: Byte = -1,
    val symbol: Char = '\n',
    val text: String = "line\n\tquotes\"\\\u03bc",
    val positive: Float = Float.POSITIVE_INFINITY,
    val negative: Double = Double.NEGATIVE_INFINITY,
    val invalid: Double = Double.NaN,
    val minimum: Long = Long.MIN_VALUE,
    val elements: Array<Mark> = [Mark.LEFT, Mark.RIGHT],
)
@Spelling class Example

private fun spelling() {
    val tag = Example::class.annotations.single() as Spelling
    tag.elements[0] = Mark.RIGHT
    check(tag.elements.first() == Mark.LEFT)
    // The JDK default map need not enumerate members in declaration order.
    val shown = tag.toString()
    for (entry in listOf(
        "signed=(byte)0xff", "symbol='\\n'", """line\n\tquotes\"\\\u03bc""",
        "positive=1.0f/0.0f", "negative=-1.0/0.0", "invalid=0.0/0.0",
        "minimum=-9223372036854775808L", "elements={LEFT, RIGHT}",
    )) check(entry in shown) { "Missing $entry in $shown" }
}

annotation class Tokens(val kind: KClass<*> = Int::class, val kinds: Array<KClass<*>> = [Int::class])
@Tokens class Primitive
@Tokens(Int::class, [Int::class]) class PrimitiveCopy
@Tokens(java.lang.Integer::class) class Boxed
@Tokens(kinds = [java.lang.Integer::class]) class BoxedArray
annotation class Count(val value: Int = 7)
annotation class Options(vararg val terms: String)
@Count class Seven
@Options class Empty
@Options("first", "second") class PairOfNames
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
@Solo class Single
@Solo("fixed") class Specified
@Buffers class Buffered
@Contract class Many
@Contract("fixed") class Partial
@Contract("FB") class EqualHashA
@Contract("Ea") class EqualHashB

private inline fun read(owner: KClass<*>, name: String, value: () -> String) = try {
    value()
} catch (missing: java.lang.annotation.IncompleteAnnotationException) {
    check(missing.annotationType() == owner.java && missing.elementName() == name)
    "missing"
}

private fun tokenIdentity() {
    val primitive = Primitive::class.annotations.single() as Tokens
    val copy = PrimitiveCopy::class.annotations.single() as Tokens
    val boxed = Boxed::class.annotations.single() as Tokens
    val array = BoxedArray::class.annotations.single() as Tokens
    check(primitive.kind.java != boxed.kind.java && primitive.kinds.single().java != array.kinds.single().java)
    check(primitive == copy && primitive.hashCode() == copy.hashCode())
    check(primitive != boxed && boxed != primitive && primitive != array && array != primitive)
    val kind = (127 * "kind".hashCode()) xor Int::class.java.hashCode()
    val kinds = (127 * "kinds".hashCode()) xor arrayOf(Int::class.java).contentHashCode()
    check(primitive.hashCode() == kind + kinds)
}

// A missing value must fail at the getter, after discovery and other valid reads.
fun required(indexed: KClass<*>, generated: Boolean): List<String> {
    val single = Single::class.annotations.single() as Solo
    val fixed = Specified::class.annotations.single() as Solo
    val many = Many::class.annotations.single() as Contract
    val partial = indexed.annotations.single() as Contract
    check(many.annotationClass == Contract::class && partial.annotationClass == Contract::class)
    check(many.sibling == New::class && many.siblings.single() == Old::class)
    val scalar = read(Solo::class, "value") { single.value }
    check(read(Solo::class, "value") { otherSolo().value } == scalar)
    check(fixed != single && fixed.value == "fixed")
    val buffers = Buffered::class.annotations.single() as Buffers
    val original = buffers.hashCode()
    val originalText = buffers.toString()
    buffers.flags[0] = 9
    buffers.bits[0] = false
    buffers.bytes[0] = 0
    buffers.shorts[0] = 0
    buffers.symbols[1] = 'z'
    buffers.longs[1] = 0L
    buffers.floats[1] = 0.0f
    buffers.doubles[1] = 0.0
    buffers.labels[0] = "changed"
    buffers.children[0] = buffers.children[1]
    check(buffers.flags.contentEquals(intArrayOf(1, 2)) && buffers.labels.single() == "A")
    check(buffers.bits.contentEquals(booleanArrayOf(true, false)))
    check(buffers.bytes.contentEquals(byteArrayOf(-1, 127)))
    check(buffers.shorts.contentEquals(shortArrayOf(-32768, 32767)))
    check(buffers.symbols.contentEquals(charArrayOf('a', 'β')))
    check(buffers.longs.contentEquals(longArrayOf(Long.MIN_VALUE, Long.MAX_VALUE)))
    check(buffers.floats.contentEquals(floatArrayOf(Float.NaN, -0.0f)))
    check(buffers.doubles.contentEquals(doubleArrayOf(Double.NEGATIVE_INFINITY, -0.0)))
    check(buffers.children[0].target == "child" && buffers.hashCode() == original)
    check(buffers.toString() == originalText)
    if (scalar == "missing") {
        check(single == single && !single.equals(many))
        check(single.hashCode() == 0 && single.toString() == "@external.Solo()")
        fun field(name: String, hash: Int): Int = (127 * name.hashCode()) xor hash
        val common = field("sibling", New::class.java.hashCode()) +
            field("siblings", arrayOf(Old::class.java).contentHashCode())
        check(many.hashCode() == common && partial.hashCode() == common + field("value", "fixed".hashCode()))
        val text = partial.toString()
        check(text.startsWith("@external.Contract(") && text.endsWith(")"))
        check("sibling=external.New.class" in text && "siblings={external.Old.class}" in text && "value=\"fixed\"" in text)
        // The JVM annotation proxy throws NPE comparing distinct incomplete records.
        // Generated records should compare their remaining fields, including array contents.
        if (generated) {
            val duplicate = otherFile()
            val a = EqualHashA::class.annotations.single() as Contract
            val b = EqualHashB::class.annotations.single() as Contract
            check(a.hashCode() == b.hashCode() && a != b && b != a)
            check(single != fixed)
            check(many == duplicate && duplicate == many)
            check(many != partial && partial != many)
        }
    }
    return listOf(
        scalar,
        read(Contract::class, "value") { many.value },
        read(Contract::class, "kind") { many.kind.simpleName!! },
        read(Contract::class, "kinds") { many.kinds.single().simpleName!! },
        partial.value,
        read(Contract::class, "kind") { partial.kind.simpleName!! },
    )
}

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
    spelling()
    tokenIdentity()
    val explicit = read(Explicit::class.annotations.single() as Outer)
    val literal = read(Literal::class.annotations.single() as Outer)
    val local = (LocalOwner::class.annotations.single() as Local).text.target
    check(literal == explicit) { "Literal $literal differs from explicit $explicit" }
    check(indexed(Indexed::class) == explicit)
    check(local == explicit.first())
    // The plain K2 consumer also inlines the library body without any compiler plugin.
    check(inlineDefault { it } == explicit.first())
    check(inlineTwin { it } == explicit.first())
    check(privateDefault() == explicit.first())
    check((Seven::class.annotations.single() as Count).value == 7)
    check((Empty::class.annotations.single() as Options).terms.isEmpty())
    check((PairOfNames::class.annotations.single() as Options).terms.toList() == listOf("first", "second"))
    val cells = mixed(MixedLiteral::class.annotations)
    check(cells == explicit.last()) { "Unindexed outer saw $cells instead of ${explicit.last()}" }
    check(mixed(MixedIndexed::class.annotations) == cells)
    return explicit
}
KOTLIN
        cat > "$src/Twin.kt" <<'KOTLIN'
package typed
import external.Contract
@Contract class Duplicate
@external.Solo class TwinSolo
fun otherSolo() = TwinSolo::class.annotations.single() as external.Solo
fun otherFile() = Duplicate::class.annotations.single() as Contract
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

fun main(args: Array<String>) {
    val direct = (Direct::class.annotations.single() as Label).text
    val bundle = Literal::class.annotations.single() as Bundle
    val literal = bundle.entries.single()
    val fixed = (Explicit::class.annotations.single() as Bundle).entries.single()
    check(bundle.stamp == literal.text && literal.code == 7 && fixed.code == 9)
    println("state " + listOf(direct, literal.text, indexed(Indexed::class), fixed.text))
    println("typed " + typed.probe())
    println("hidden " + access.probe())
    println("effects " + typed.effects())
    println("required " + typed.required(typed.Partial::class, args.single() == "history"))
}
KOTLIN
        for value in original updated; do
            kind=Old number=One bound=2147483647
            scalar=' = "present"' single=' = Old::class' multiple=' = [New::class]'
            required='[present, present, Old, New, fixed, Old]'
            removed=' = [First.READY]' retained=' = [GateToken()]' added='' effects='[first, nested]'
            if [[ $value == updated ]]; then
                kind=New number=Two bound=-2147483648
                scalar='' single='' multiple='' required='[missing, missing, missing, missing, fixed, missing]'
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
private class Secret$kind { companion object { init { error("indexed token initialized") } } }
annotation class Wrap(val many: Array<kotlin.reflect.KClass<*>>)
annotation class Token(
    val one: kotlin.reflect.KClass<*> = Secret$kind::class,
    val many: Array<kotlin.reflect.KClass<*>> = [Array<Secret$kind>::class],
    val wrapped: Wrap = Wrap([Secret$kind::class]),
    val nested: Array<Wrap> = [Wrap([Secret$kind::class])],
)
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
annotation class Solo(val value: String$scalar)
annotation class Buffers(
    val value: String$scalar,
    val flags: IntArray = [1, 2],
    val bits: BooleanArray = [true, false],
    val bytes: ByteArray = [-1, 127],
    val shorts: ShortArray = [-32768, 32767],
    val symbols: CharArray = ['a', 'β'],
    val longs: LongArray = [Long.MIN_VALUE, Long.MAX_VALUE],
    val floats: FloatArray = [Float.NaN, -0.0f],
    val doubles: DoubleArray = [Double.NEGATIVE_INFINITY, -0.0],
    val labels: Array<String> = ["A"],
    val children: Array<Text> = [Text("child"), Text("other")],
)
annotation class Contract(
    val value: String$scalar,
    val kind: kotlin.reflect.KClass<*>$single,
    val kinds: Array<kotlin.reflect.KClass<*>>$multiple,
    val sibling: kotlin.reflect.KClass<*> = New::class,
    val siblings: Array<kotlin.reflect.KClass<*>> = [Old::class],
)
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
                if grep -Eq 'class external/(Unindexed|Opaque)' "$folder/outer.bytecode"; then exit 1; fi
                if grep -aElR 'external/(LocalSecret|SecretOld|SecretNew)' "$folder/history/build/classes/kotlin/main"; then
                    echo "Private class literal escaped the library" >&2
                    exit 1
                fi
                if compgen -G "$folder/history/build/install/history/lib/kotlin-reflect-*.jar"; then exit 1; fi
            fi
            for lane in plain history; do
                root="$folder/$lane/build/install/$lane"
                if [[ $value == updated ]]; then cp "$folder/lib/build/libs/lib.jar" "$root/lib/lib.jar"; fi
                "$root/bin/$lane" "$lane" > "$folder/frozen-$value-$lane.txt"
                cat "$folder/frozen-$value-$lane.txt"
                if [[ $value == updated ]]; then
                    cp "$folder/library-original.jar" "$root/lib/lib.jar"
                    "$root/bin/$lane" "$lane" | diff -u "$folder/frozen-original-$lane.txt" -
                fi
            done
            grep -Fxq "state [$value, $value, $value, fixed]" "$folder/frozen-$value-plain.txt"
            grep -Fxq "typed [$value, $kind, $kind/Old, One/$number, $bound, $value/fixed]" "$folder/frozen-$value-plain.txt"
            grep -Fxq "hidden Secret$kind/LocalSecret" "$folder/frozen-$value-plain.txt"
            grep -Fxq "effects $effects" "$folder/frozen-$value-plain.txt"
            grep -Fxq "required $required" "$folder/frozen-$value-plain.txt"
            diff -u "$folder/frozen-$value-"{plain,history}.txt
        done
        bash integration/annotation-text/check.sh "$folder" ${REFLEKT_ANNOTATION_JAVA:+"$REFLEKT_ANNOTATION_JAVA"}
        javap -p "$folder/outer/build/classes/kotlin/main/external/"ReflektAnnotation_*.class > "$folder/instances.bytecode"
        test "$(grep -c ' implements external.Text ' "$folder/instances.bytecode")" -eq 3
        # Typed.kt shares quoting across many implementations. Twin.kt keeps two local copies.
        javap -p -c "$folder/history/build/classes/kotlin/main/typed/"ReflektLiterals_*.class > "$folder/literals.bytecode"
        test "$(grep -c 'reflektQuote(java.lang.String' "$folder/literals.bytecode")" -eq 1
        if grep -Eq 'external/|ReflektAnnotation_' "$folder/literals.bytecode"; then exit 1; fi
        if compgen -G "$folder/outer/build/classes/kotlin/main/external/ReflektLiterals_*.class"; then exit 1; fi
        # A wrapper array per field or a defensive copy in hashCode allocates on every read.
        javap -p -c "$folder/history/build/classes/kotlin/main/typed/"ReflektAnnotation_*.class |
            sed -n '/public final int hashCode();/,/^$/p' > "$folder/hash.bytecode"
        grep -Fq 'java/util/Arrays.hashCode:' "$folder/hash.bytecode"
        if grep -Eq 'anewarray.*class java/lang/Object|\.clone:' "$folder/hash.bytecode"; then
            echo "Annotation hashCode allocates an array" >&2
            exit 1
        fi
        # One lookup per level with omitted arguments. Branch duplication grows exponentially.
        javap -p -c "$folder/history/build/classes/kotlin/main/query/"*.class > "$folder/frozen.bytecode"
        count=$(grep -c 'IndexKt.annotationDefaults:' "$folder/frozen.bytecode" || true)
        [[ $count == 6 ]] || { echo "Expected 1 + 2 + 3 default lookups, found $count" >&2; exit 1; }
        ;;
esac
