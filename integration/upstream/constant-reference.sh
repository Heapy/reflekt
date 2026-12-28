#!/usr/bin/env bash
# A normal Kotlin file, no compiler plugins or Full. Only the client recompiles.
set -euo pipefail
version=${1:-2.5.0}
[[ "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || exit 2
mkdir -p build/upstream
project=$(mktemp -d build/upstream/constant-reference.XXXXXX)
echo "artifacts $project"
src=$project/src/main/kotlin
mkdir -p "$src"
echo 'rootProject.name = "constant-reference"' > "$project/settings.gradle.kts"
cat > "$project/build.gradle.kts" <<GRADLE
plugins {
    kotlin("jvm") version "$version"
    application
}
repositories { mavenCentral() }
application { mainClass = "sample.MainKt" }
GRADLE
cat > "$src/Part.kt" <<'KOTLIN'
package sample
const val CODE = 42
KOTLIN
cat > "$src/Main.kt" <<'KOTLIN'
package sample
fun main() {
    val key = ::CODE
    println("answer " + key.get())
}
KOTLIN
for phase in initial edited clean; do
    tasks=(:clean :run)
    if [[ $phase == edited ]]; then
        echo '// Only the client changed.' >> "$src/Main.kt"
        tasks=(:run)
    fi
    log=$project/$phase.log
    ./gradlew -p "$project" --no-build-cache -Pkotlin.incremental=true -Pkotlin.compiler.execution.strategy=in-process \
        --console=plain "${tasks[@]}" > "$log" 2>&1 ||
        { tail -30 "$log"; exit 1; }
    grep -Fxq 'answer 42' "$log"
    cp "$project/build/classes/kotlin/main/sample/"'MainKt$main$key$1.class' "$project/$phase.class"
    javap -p -c -l "$project/$phase.class" > "$project/$phase.txt"
    echo "$version $phase $(grep 'line 3:' "$project/$phase.txt")"
done
cmp "$project/initial.class" "$project/clean.class"
grep -Fq 'line 3: 0' "$project/clean.txt"
grep -Fq 'line 3: 2' "$project/edited.txt"
# The low byte of start_pc is the only byte that changes in the entire class.
cmp -l "$project/clean.class" "$project/edited.class" > "$project/changes" || test "$?" -eq 1
test "$(wc -l < "$project/changes")" -eq 1
grep -Eq '^[[:space:]]*[0-9]+[[:space:]]+0[[:space:]]+2$' "$project/changes"
