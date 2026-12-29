#!/usr/bin/env bash
# Identical source basenames must retain independent providers across addition, facade rename and deletion.
set -euo pipefail
cd "$(dirname "$0")/.."
version=${1:-2.5.0}
[[ "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || exit 2
folder=build/provider-history-$version
python3 integration/sync_consumer.py "$folder"
src=$folder/routes/src/main/kotlin
mkdir -p "$src"/{left,right,type}
echo 'include("routes", "directory-links")' >> "$folder/settings.gradle.kts"
cat > "$folder/routes/build.gradle.kts" <<'GRADLE'
plugins {
    kotlin("jvm")
    id("io.heapy.reflekt")
    application
}
reflekt { dsl.set(true) }
application { mainClass = "cases.DiscoverKt" }
GRADLE
cat > "$src/Discover.kt" <<'KOTLIN'
package cases

import io.heapy.reflekt.Reflekt
import kotlin.reflect.KCallable
import kotlin.reflect.KProperty

// Both fields have the same nominal getter as the real function in LeftRoutes.
private fun read(key: KCallable<*>) = listOf((key as? KProperty<*>)?.isConst, key.call())

fun main() {
    check(read(::level) == listOf(true, 1))
    check(read(::Level) == listOf(false, 2))
    check(read(::getLevel) == listOf(null, 3))
    val result = Reflekt.topLevelFunctions().filter { it.name == "route" }.map { f ->
        val value = if (f.parameters.single().type.classifier == Int::class) 1 else "two"
        f.call(value).toString()
    }
    println("routes " + result.sorted() + " type=" + (Reflekt.findClass("cases.route") != null))
}
KOTLIN
cat > "$src/left/Routes.kt" <<'KOTLIN'
@file:JvmName("LeftRoutes")
package cases
fun route(number: Int) = "left" + number
const val level = 1
@JvmField val Level = 2
fun getLevel() = 3
KOTLIN
right() {
    cat > "$src/right/Routes.kt" <<KOTLIN
@file:JvmName("$1")
package cases
fun route(word: String) = "right" + word
KOTLIN
}
assert_incremental() {
    local module=$1 report
    report=$(find "$folder/build/reports/kotlin-build" -newer "$folder/started" -name '*.txt')
    awk -v header="Compilation log for task ':$module:compileKotlin':" '
        /^Task / { active = 0 }
        /^Compilation log for task / { active = $0 == header }
        active && /Non-incremental compilation/ { rebuild = 1 }
        active && /Incremental compilation completed/ { completed++ }
        END { exit rebuild || completed != 1 }
    ' "$report" || { echo "Expected an incremental compile of $module in $report" >&2; exit 1; }
}
check_routes() {
    local tag=$1 expected=$2 count=$3
    shift 3
    touch "$folder/started"
    ./gradlew -p "$folder" -Pcompiler="$version" -Pkotlin.incremental=true --no-build-cache --console=plain \
        "$@" :routes:run > "$folder/$tag.log" 2>&1 || { tail -60 "$folder/$tag.log"; exit 1; }
    grep -Fx "routes $expected" "$folder/$tag.log"
    find "$folder/routes/build/classes/kotlin/main/cases" -name 'ReflektIndex_*.class' |
        sed -nE 's|.*/(ReflektIndex_[a-f0-9]+.class)$|\1|p' | LC_ALL=C sort > "$folder/$tag.providers"
    test "$(wc -l < "$folder/$tag.providers")" -eq "$count"
    test "$(wc -l < "$folder/routes/build/reflekt/main/META-INF/services/io.heapy.reflekt.index.ReflektIndex")" -eq 1
    if [[ $tag != clean* ]]; then assert_incremental routes; fi
}
link_tasks=(:directory-links:run :directory-links:withForeign)
directory_output=$folder/directory-links/build/reflekt/main
override=$folder/directory-links/src/main/kotlin/Override.kt
directory_snapshot() {
    local tag=$1
    grep -Fx "directory links first OK" "$folder/$tag.log"
    grep -Fx "directory links foreign.Base OK" "$folder/$tag.log"
    grep -Fq 'Reflekt skipped links.Optional' "$folder/$tag.log"
    (cd "$directory_output" && find . -type f -exec shasum -a 256 '{}' + | LC_ALL=C sort) \
        > "$folder/$tag.directories"
    test "$(wc -l < "$folder/$tag.directories")" -eq 3
}
check_routes clean-left '[left1] type=false' 2 :routes:clean :directory-links:clean "${link_tasks[@]}"
directory_snapshot clean-left
right RightRoutes
mv "$override" "$folder/unlinked.kt"
check_routes added '[left1, righttwo] type=false' 3 :directory-links:indexReflekt
assert_incremental directory-links
test "$(wc -l < "$directory_output/META-INF/services/io.heapy.reflekt.index.ReflektIndex")" -eq 1
test "$(find "$directory_output" -name '*.class' | wc -l)" -eq 1
mv "$folder/unlinked.kt" "$override"
check_routes clean-both '[left1, righttwo] type=false' 3 :routes:clean "${link_tasks[@]}"
assert_incremental directory-links
directory_snapshot clean-both
diff -u "$folder"/{clean-left,clean-both}.directories
diff -u "$folder"/{added,clean-both}.providers
echo 'package cases; class route(val flag: Boolean)' > "$src/type/Routes.kt"
check_routes with-type '[left1, righttwo] type=true' 4
right OtherRoutes
check_routes renamed '[left1, righttwo] type=true' 4
check_routes clean-renamed '[left1, righttwo] type=true' 4 :routes:clean :directory-links:run --args=cold
grep -Fx "directory links cold OK" "$folder/clean-renamed.log"
diff -u "$folder"/{renamed,clean-renamed}.providers
rm "$src"/{type,right}/Routes.kt
check_routes removed '[left1] type=false' 2
diff -u "$folder"/{removed,clean-left}.providers
