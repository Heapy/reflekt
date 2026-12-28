#!/usr/bin/env bash
# Plain Kotlin. Recompile both clients against the unchanged package part.
set -euo pipefail
version=${1:-2.5.0}
[[ "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || exit 2
mkdir -p build/upstream
project=$(mktemp -d build/upstream/multifile.XXXXXX)
echo "artifacts $project"
src=$project/src/main/kotlin
mkdir -p "$src"
echo 'rootProject.name = "multifile"' > "$project/settings.gradle.kts"
cat > "$project/build.gradle.kts" <<GRADLE
plugins {
    kotlin("jvm") version "$version"
    application
}
repositories { mavenCentral() }
application { mainClass = "sample.MainKt" }
GRADLE
cat > "$src/Part.kt" <<'KOTLIN'
@file:JvmMultifileClass
@file:JvmName("Bundle")
package sample

fun answer() = 42
val title get() = "title"
fun function() = ::answer
fun property() = ::title
KOTLIN
cat > "$src/Foreign.kt" <<'KOTLIN'
package client
import sample.answer
import sample.title

fun function() = ::answer
fun property() = ::title
KOTLIN
cat > "$src/Main.kt" <<'KOTLIN'
package sample

fun main() {
    val crossFunction = runCatching { client.function() }.exceptionOrNull()
    val crossProperty = runCatching { client.property() }.exceptionOrNull()
    println("owners " + listOf(function() == ::answer, property() == ::title,
        crossFunction?.javaClass?.simpleName, crossProperty?.javaClass?.simpleName))
}
KOTLIN
for phase in initial edited clean; do
    tasks=(:run)
    expected='[true, true, IllegalAccessError, IllegalAccessError]'
    if [[ $phase == edited ]]; then
        for file in Main Foreign; do echo '// comment' >> "$src/$file.kt"; done
        expected='[false, false, null, null]'
    elif [[ $phase == clean ]]; then
        tasks=(:clean :run)
    fi
    log=$project/$phase.log
    ./gradlew -p "$project" --no-build-cache -Pkotlin.incremental=true --console=plain "${tasks[@]}" > "$log" 2>&1 ||
        { tail -30 "$log"; exit 1; }
    echo "$version $phase $(grep '^owners ' "$log")"
    grep -Fxq "owners $expected" "$log"
done
