#!/usr/bin/env bash
# Keep the owner and its query in different files. Kotlin IC may recompile either file alone.
set -euo pipefail
cd "$(dirname "$0")/.."
version=${1:-2.5.0}
[[ "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || exit 2
case ${2:-all} in
    private|nested|strict|proof|invalidated|internal|excluded|all) ;;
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
    indexIncludes.set(setOf("api.Changing", "api.Catalog", "api.Catalog.*", "api.Model"))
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
    if [[ "$changed" != "$1.kt" ]] || grep -Fq 'Non-incremental compilation' "$report"; then
        echo "Expected only $1.kt to recompile. See $report" >&2
        grep -E ' <-|incremental compilation' "$report" >&2 || true
        exit 1
    fi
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
        query 'Catalog::class.nestedClasses.map { it.simpleName }.sortedBy { it }'
        compile nested-public :history:clean -Pfull=true
        echo 'package api; class Catalog { private class Entry }' > "$src/Catalog.kt"
        compile nested-hidden -Pfull=true
        assert_recompiled Catalog
        compile nested-clean :history:clean -Pfull=true
        grep -Fxq 'state [Entry]' "$folder/nested-clean.txt"
        diff -u "$folder/nested-hidden.txt" "$folder/nested-clean.txt"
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
        echo 'package api; class Model(val n: Int)' > "$src/Model.kt"
        query 'Model::class.members.size'
        compile safe :history:clean -Pmode=STRICT
        echo 'package api; class Model(val n: Int) { inline fun <reified T> matches(x: Any) = x is T }' > "$src/Model.kt"
        for state in changed clean; do
            extra=()
            if [[ $state == clean ]]; then extra+=(:history:clean); fi
            if ./gradlew -p "$folder" -Pcompiler="$version" -Pkotlin.incremental=true --no-build-cache --console=plain \
                -Pmode=STRICT "${extra[@]}" :history:compileKotlin >"$folder/$state.log" 2>&1; then
                echo "STRICT accepted incomplete metadata after $state" >&2
                exit 1
            fi
            grep -E 'Query.kt.*Reflekt STRICT: members .indexed operation' "$folder/$state.log"
        done
        echo 'package api; class Model(val n: Int)' > "$src/Model.kt"
        compile recovered -Pmode=STRICT
        diff -u "$folder/safe.txt" "$folder/recovered.txt"
        ;;
esac
