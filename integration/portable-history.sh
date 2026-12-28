#!/usr/bin/env bash
# Run after the mixed fixture publishes the JVM-only portable catalog.
set -euo pipefail
cd "$(dirname "$0")/.."
version=${1:-2.5.0}
[[ "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || exit 2
folder=build/portable-history-$version
app=$folder/app/src/main/kotlin
lib=$folder/library/src/main/kotlin
mkdir -p "$app" "$lib"
cp integration/gradle.properties "$folder/"
sed '/^rootProject.name/,$d' integration/mixed/settings.gradle.kts > "$folder/settings.gradle.kts"
echo 'include("app", "library")' >> "$folder/settings.gradle.kts"
cat > "$folder/build.gradle.kts" <<'GRADLE'
plugins {
    kotlin("jvm") apply false
    id("io.heapy.reflekt.portable") apply false
}
GRADLE
echo 'plugins { kotlin("jvm") }' > "$folder/library/build.gradle.kts"
cat > "$folder/app/build.gradle.kts" <<'GRADLE'
plugins {
    kotlin("jvm")
    id("io.heapy.reflekt.portable")
    application
}
dependencies {
    implementation(project(":library"))
    implementation("io.heapy.reflekt:reflekt-portable-jvm:2.0.0-SNAPSHOT")
}
application { mainClass = "query.MainKt" }
GRADLE
for name in Local External; do
    cat > "$app/Query$name.kt" <<KOTLIN
package query
import io.heapy.reflekt.portable.catalogOf
fun query$name() = catalogOf(api.$name::class).types.single()
KOTLIN
done
cat > "$app/Main.kt" <<'KOTLIN'
package query
fun main() {
    for (entry in listOf(queryLocal(), queryExternal())) {
        val made = try {
            entry.create()
            true
        } catch (_: IllegalArgumentException) {
            false
        }
        check(made == entry.canCreate)
        println("factory " + entry.qualifiedName + " " + made)
    }
}
KOTLIN

run() {
    local tag=$1
    shift
    touch "$folder/started"
    ./gradlew -p "$folder" -Pcompiler="$version" -Pkotlin.incremental=true --no-build-cache --console=plain \
        "$@" :app:run > "$folder/$tag.log" 2>&1 || { tail -60 "$folder/$tag.log" >&2; exit 1; }
    grep '^factory ' "$folder/$tag.log" > "$folder/$tag.txt"
    javap -p -c "$folder/app/build/classes/kotlin/main/query/"Query*Kt*.class > "$folder/$tag.bytecode"
}
compare() {
    local tag=$1
    shift
    run "$tag"
    local reports=("$folder"/build/reports/kotlin-build/*.txt)
    local report=${reports[${#reports[@]}-1]} changed expected
    [[ "$report" -nt "$folder/started" ]] || { echo "Missing fresh Kotlin build report" >&2; exit 1; }
    changed=$(sed -nE 's|^ *([^/]+)/src/main/kotlin/([^ ]+) <-.*|\1/\2|p' "$report" | sort -u)
    expected=$(printf '%s.kt\n' "$@" | sort -u)
    if [[ "$changed" != "$expected" ]] || grep -Fq 'Non-incremental compilation' "$report"; then
        echo "Expected only $* to recompile. See $report" >&2
        grep -E ' <-|incremental compilation' "$report" >&2 || true
        exit 1
    fi
    run "$tag-clean" :app:clean :library:clean
    diff -u "$folder/$tag.txt" "$folder/$tag-clean.txt"
    diff -u "$folder/$tag.bytecode" "$folder/$tag-clean.bytecode"
}
model() {
    echo "package api; class $2$3" > "$1/$2.kt"
}
optional='(val n: Int = 1)'
required='(val n: Int)'
overload='(val n: Int = 1) { constructor(text: String = "") : this(text.length) }'
model "$app" Local "$optional"
model "$lib" External "$optional"
run baseline :app:clean :library:clean
model "$app" Local "$required"
compare required app/Local app/QueryLocal
model "$app" Local "$optional"
model "$lib" External "$required"
compare restored app/Local app/QueryLocal library/External app/QueryExternal
model "$app" Local "$overload"
model "$lib" External "$optional"
compare overload app/Local app/QueryLocal library/External app/QueryExternal
model "$lib" External "$overload"
compare external library/External app/QueryExternal
for state in baseline:true:true required:false:true restored:true:false overload:false:true external:false:false; do
    IFS=: read -r tag first second <<< "$state"
    printf 'factory api.Local %s\nfactory api.External %s\n' "$first" "$second" | diff -u - "$folder/$tag.txt"
done
