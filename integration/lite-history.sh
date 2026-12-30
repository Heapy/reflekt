#!/usr/bin/env bash
# A change to liteClass also changes how calls to the unchanged litePrimary are lowered.
set -euo pipefail
cd "$(dirname "$0")/.."
source integration/consumer-evidence.sh
version=${1:-2.5.0}
[[ "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || exit 2
folder=build/lite-history-$version
app=$folder/app/src/main/kotlin
lib=$folder/library/src/main/kotlin
adapter_project "$folder"
cat > "$folder/library/build.gradle.kts" <<'GRADLE'
plugins { kotlin("jvm") }
dependencies {
    api("org.jetbrains.kotlinx:kotlinx.reflect.lite:1.2.0-RC")
    api(kotlin("metadata-jvm"))
}
GRADLE
cat > "$folder/app/build.gradle.kts" <<'GRADLE'
import io.heapy.reflekt.ReflectionMode
plugins {
    kotlin("jvm")
    id("io.heapy.reflekt")
    application
}
dependencies { implementation(project(":library")) }
application { mainClass = "query.MainKt" }
kotlin.compilerOptions.freeCompilerArgs.add("-Xverify-ir=error")
reflekt { mode.set(ReflectionMode.REPORT) }
GRADLE
cat > "$app/First.kt" <<'KOTLIN'
package query
import kotlinx.reflect.lite.jvm.kotlin as asLite
fun <T : Any> reflect(type: Class<T>) = type.asLite
KOTLIN
cat > "$app/Second.kt" <<'KOTLIN'
package query
import kotlinx.reflect.lite.KClass
import kotlinx.reflect.lite.full.primaryConstructor
fun <T : Any> create(type: KClass<T>) = type.primaryConstructor
KOTLIN
cat > "$app/Main.kt" <<'KOTLIN'
package query
class Item(val id: Int)
fun main() {
    check(create(reflect(Item::class.java)) != null)
    println("route item")
}
KOTLIN
cat > "$lib/Primary.kt" <<'KOTLIN'
package io.heapy.reflekt.lite
import kotlinx.reflect.lite.KClass
import kotlinx.reflect.lite.full.primaryConstructor
fun <T : Any> litePrimary(type: KClass<T>) = type.primaryConstructor.also {
    println("route primary")
}
KOTLIN
marker() {
    cat > "$lib/Marker.kt" <<KOTLIN
package io.heapy.reflekt.lite
import kotlinx.reflect.lite.jvm.kotlin as asLite
fun <T : Any> $1(type: Class<T>) = type.asLite.also {
    println("route class")
}
KOTLIN
}

observe() {
    local tag=$1
    shift
    touch "$folder/started"
    ./gradlew -p "$folder" -Pcompiler="$version" -Pkotlin.incremental=true --no-build-cache --console=plain --info \
        "$@" :app:run > "$folder/$tag.log" 2>&1 || { tail -40 "$folder/$tag.log"; exit 1; }
    if [[ $tag == *-incremental ]]; then verify_recompiled "$folder" library/Marker app/First app/Second; fi
    grep '^route ' "$folder/$tag.log" > "$folder/$tag.out"
    sed -n '/Reflekt REPORT:/p' "$folder/$tag.log" | LC_ALL=C sort > "$folder/$tag.report"
    local classes=$folder/app/build/classes/kotlin/main/query
    javap -p -c "$classes/"{First,Second}Kt.class > "$folder/$tag.bytecode"
}
check_history() {
    local state=$1
    diff -u "$folder/$state-clean.out" "$folder/$state-incremental.out"
    diff -u "$folder/$state-clean.report" "$folder/$state-incremental.report"
    diff -u "$folder/$state-clean.bytecode" "$folder/$state-incremental.bytecode"
}

marker missingClass
observe absent-clean :app:clean :library:clean
diff -u <(echo 'route item') "$folder/absent-clean.out"
test "$(grep -c 'Lite adapter is absent' "$folder/absent-clean.report")" -eq 2
grep -q 'getLiteKClass:' "$folder/absent-clean.bytecode"
grep -q 'getPrimaryConstructor:' "$folder/absent-clean.bytecode"
marker liteClass
observe present-incremental
observe present-clean :app:clean :library:clean
diff -u <(printf 'route %s\n' class primary item) "$folder/present-clean.out"
if grep -q 'Lite adapter is absent' "$folder/present-clean.report"; then exit 1; fi
grep -q 'MarkerKt.liteClass:' "$folder/present-clean.bytecode"
grep -q 'PrimaryKt.litePrimary:' "$folder/present-clean.bytecode"
check_history present
marker missingClass
observe absent-incremental
check_history absent
marker liteClass
echo 'fun liteClass(value: String) = value' >> "$lib/Marker.kt"
verify_broken_link "$folder" "$version" ambiguous "Missing or ambiguous helper liteClass" library/Marker app/First app/Second
echo "Lite adapter addition, removal and ambiguity matched clean builds on $version"
