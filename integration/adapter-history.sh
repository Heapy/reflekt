#!/usr/bin/env bash
# Only generated calls name the two helpers whose signatures change.
set -euo pipefail
cd "$(dirname "$0")/.."
source integration/consumer-evidence.sh
version=${1:-2.5.0}
[[ "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || exit 2
folder=build/adapter-history-$version
app=$folder/app/src/main/kotlin
lib=$folder/library/src/main/kotlin
mkdir -p "$app" "$lib"
cp integration/gradle.properties "$folder/"
sed '/^rootProject.name/,$d' integration/settings.gradle.kts > "$folder/settings.gradle.kts"
echo 'include("app", "library")' >> "$folder/settings.gradle.kts"
cat > "$folder/build.gradle.kts" <<'GRADLE'
plugins {
    kotlin("jvm") apply false
    id("io.heapy.reflekt") apply false
}
GRADLE
echo 'plugins { kotlin("jvm") }' > "$folder/library/build.gradle.kts"
cat > "$folder/app/build.gradle.kts" <<'GRADLE'
plugins {
    kotlin("jvm")
    id("io.heapy.reflekt")
    application
}
configurations.configureEach { exclude(group = "io.heapy.reflekt", module = "reflekt-runtime") }
dependencies {
    implementation(project(":library"))
    implementation("io.heapy.reflekt:reflekt-core:2.0.0-SNAPSHOT")
}
application { mainClass = "query.MainKt" }
GRADLE
for name in First Second; do
    cat > "$app/$name.kt" <<KOTLIN
package query
import kotlin.reflect.KCallable
import kotlin.reflect.full.contextParameters
@OptIn(ExperimentalContextParameters::class)
fun read$name(callable: KCallable<*>) = callable.contextParameters
KOTLIN
done
cat > "$app/Flag.kt" <<'KOTLIN'
package query
import kotlin.reflect.KClass
fun finalFlag(type: KClass<*>) = type.isFinal
KOTLIN
cat > "$app/Explicit.kt" <<'KOTLIN'
package io.heapy.reflekt.runtime
import kotlin.reflect.*
import query.Box
fun indexedSingleConstructor(type: KClass<*>): KFunction<*> {
    check(type == Box::class)
    return ::Box
}
KOTLIN
cat > "$app/Main.kt" <<'KOTLIN'
package query
import io.heapy.reflekt.runtime.*
import kotlin.reflect.KCallable
class Box
private fun ordinary(): KCallable<*> = ::Box
fun main() {
    check(readFirst(::main).isEmpty() && readSecond(::main).isEmpty())
    // Neither receiver came from lookup fusion. The library provides no invocation targets.
    check(ordinary().call() is Box)
    check(indexedSingleConstructor(Box::class).call() is Box)
    check(finalFlag(String::class) && !finalFlag(Any::class))
    println("Both adapters linked")
}
KOTLIN
build() {
    ./gradlew -p "$folder" -Pcompiler="$version" -Pkotlin.incremental=true --no-build-cache --console=plain "$@"
}
adapter() {
    cat > "$lib/Adapter.kt" <<KOTLIN
package io.heapy.reflekt.runtime
import kotlin.reflect.*
fun indexedContextParameters($1): List<$2> = emptyList()
KOTLIN
}
flags() {
    cat > "$lib/Flags.kt" <<KOTLIN
package io.heapy.reflekt.runtime
import kotlin.reflect.KClass
fun indexedClassFlag(type: KClass<*>$1): Boolean = type == String::class
KOTLIN
}
valid() {
    local tag=$1
    shift
    adapter 'receiver: KCallable<*>' KParameter
    flags ', flag: Int'
    build "$@" :app:run > "$folder/$tag.log" 2>&1 || { tail -40 "$folder/$tag.log"; exit 1; }
    grep -Fxq 'Both adapters linked' "$folder/$tag.log"
    javap -p -c "$folder/app/build/classes/kotlin/main/query/"{First,Second,Flag,Main}Kt.class > "$folder/$tag.bytecode"
    [[ $(grep -c 'AdapterKt.indexedContextParameters:' "$folder/$tag.bytecode") -eq 2 ]]
    grep -q 'ExplicitKt.indexedSingleConstructor:' "$folder/$tag.bytecode"
    grep -q 'FlagsKt.indexedClassFlag:' "$folder/$tag.bytecode"
}
valid baseline :app:clean :library:clean
for change in result arity; do
    if [[ "$change" = result ]]; then
        # Same JVM descriptor, different generic result.
        adapter 'receiver: KCallable<*>' String
    else
        adapter '' KParameter
    fi
    verify_broken_link "$folder" "$version" "$change" "Incompatible helper indexedContextParameters" \
        library/Adapter app/First app/Second
    valid "$change-restored"
    diff -u "$folder/baseline.bytecode" "$folder/$change-restored.bytecode"
done
flags ''
verify_broken_link "$folder" "$version" flag "Incompatible helper indexedClassFlag" library/Flags app/Flag
valid flag-restored
diff -u "$folder/baseline.bytecode" "$folder/flag-restored.bytecode"
