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
echo 'include("routes")' >> "$folder/settings.gradle.kts"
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

fun main() {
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
KOTLIN
right() {
    cat > "$src/right/Routes.kt" <<KOTLIN
@file:JvmName("$1")
package cases
fun route(word: String) = "right" + word
KOTLIN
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
    if [[ $tag != clean* ]]; then
        local report
        report=$(find "$folder/build/reports/kotlin-build" -newer "$folder/started" -name '*.txt' | head -1)
        grep -Fq 'Incremental compilation completed' "$report"
    fi
}
check_routes clean-left '[left1] type=false' 2 :routes:clean
right RightRoutes
check_routes added '[left1, righttwo] type=false' 3
check_routes clean-both '[left1, righttwo] type=false' 3 :routes:clean
diff -u "$folder"/{added,clean-both}.providers
echo 'package cases; class route(val flag: Boolean)' > "$src/type/Routes.kt"
check_routes with-type '[left1, righttwo] type=true' 4
right OtherRoutes
check_routes renamed '[left1, righttwo] type=true' 4
check_routes clean-renamed '[left1, righttwo] type=true' 4 :routes:clean
diff -u "$folder"/{renamed,clean-renamed}.providers
rm "$src"/{type,right}/Routes.kt
check_routes removed '[left1] type=false' 2
diff -u "$folder"/{removed,clean-left}.providers
