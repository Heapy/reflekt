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
cat > "$folder/library/build.gradle.kts" <<'GRADLE'
plugins { kotlin("jvm") }
if (providers.gradleProperty("localCatalog").isPresent) kotlin.sourceSets.main { kotlin.srcDir("src/catalog") }
GRADLE
cat > "$folder/app/build.gradle.kts" <<'GRADLE'
plugins {
    kotlin("jvm")
    id("io.heapy.reflekt.portable")
    application
}
dependencies {
    implementation(project(":library"))
    if (!providers.gradleProperty("localCatalog").isPresent) {
        implementation("io.heapy.reflekt:reflekt-portable-jvm:2.0.0-SNAPSHOT")
    }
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
cat > "$lib/Value.kt" <<'KOTLIN'
package api
interface Value { val n: Int }
var constructions = 0
KOTLIN
cat > "$app/Main.kt" <<'KOTLIN'
package query
fun main() {
    for (entry in listOf(queryLocal(), queryExternal())) {
        api.constructions = 0
        val made = try {
            entry.create() as api.Value
        } catch (_: IllegalArgumentException) {
            null
        }
        check((made != null) == entry.canCreate)
        check(made == null || made::class == entry.type)
        val actual = made?.let { it::class.qualifiedName }
        println("factory ${entry.qualifiedName} $actual ${made?.n} ${api.constructions}")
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
verify_recompiled() {
    local reports=("$folder"/build/reports/kotlin-build/*.txt)
    local report=${reports[${#reports[@]}-1]} changed expected
    [[ "$report" -nt "$folder/started" ]] || { echo "Missing fresh Kotlin build report" >&2; exit 1; }
    changed=$(sed -nE 's@^ *([^/]+)/src/(main/kotlin|catalog)/([^ ]+) <-.*@\1/\3@p' "$report" | sort -u)
    expected=$(printf '%s.kt\n' "$@" | sort -u)
    if [[ "$changed" != "$expected" ]] || grep -Fq 'Non-incremental compilation' "$report"; then
        echo "Expected only $* to recompile. See $report" >&2
        grep -E ' <-|incremental compilation' "$report" >&2 || true
        exit 1
    fi
}
compare() {
    local tag=$1
    shift
    run "$tag"
    verify_recompiled "$@"
    run "$tag-clean" :app:clean :library:clean
    diff -u "$folder/$tag.txt" "$folder/$tag-clean.txt"
    diff -u "$folder/$tag.bytecode" "$folder/$tag-clean.bytecode"
}
model() {
    echo "package api; class $2$3 : Value { init { constructions++ } ${4:-} }" > "$1/$2.kt"
}
optional='(override val n: Int = 1)'
required='(override val n: Int)'
overload='constructor(text: String = "") : this(text.length)'
model "$app" Local "$optional"
model "$lib" External "$optional"
run baseline :app:clean :library:clean
model "$app" Local "$required"
compare required app/Local app/QueryLocal
model "$app" Local "$optional"
model "$lib" External "$required"
compare restored app/Local app/QueryLocal library/External app/QueryExternal
model "$app" Local "$optional" "$overload"
model "$lib" External "$optional"
compare overload app/Local app/QueryLocal library/External app/QueryExternal
model "$lib" External "$optional" "$overload"
compare external library/External app/QueryExternal
expected_factory() {
    if [[ $2 == true ]]; then
        echo "factory api.$1 api.$1 1 1"
    else
        echo "factory api.$1 null null 0"
    fi
}
for state in baseline:true:true required:false:true restored:true:false overload:false:true external:false:false; do
    IFS=: read -r tag first second <<< "$state"
    { expected_factory Local "$first"; expected_factory External "$second"; } | diff -u - "$folder/$tag.txt"
done

# Only the generated call refers to generatedEntry. Keep the public catalogOf API and both queries fixed.
source integration/consumer-evidence.sh
catalog=portable/catalog/src/commonMain/kotlin/Catalog.kt
local_catalog="$folder/library/src/catalog/Catalog.kt"
mkdir -p "$(dirname "$local_catalog")"
cp "$catalog" "$local_catalog"
run local-catalog -PlocalCatalog :app:clean :library:clean
diff -u "$folder/external.txt" "$folder/local-catalog.txt"
for change in missing swapped; do
    if [[ "$change" = missing ]]; then
        sed 's/fun generatedEntry(/fun legacyEntry(/' "$catalog" > "$local_catalog"
        reason='Missing or ambiguous'
    else
        sed 's/type: KClass<\*>, name: String/name: String, type: KClass<*>/' "$catalog" > "$local_catalog"
        reason=Incompatible
    fi
    for lane in incremental clean; do
        log="$folder/$change-$lane.log"
        tasks=(:app:compileKotlin)
        if [[ "$lane" = clean ]]; then tasks=(:app:clean :app:compileKotlin); fi
        touch "$folder/started"
        if ./gradlew -p "$folder" -Pcompiler="$version" -Pkotlin.incremental=true -PlocalCatalog --no-build-cache \
            --console=plain "${tasks[@]}" > "$log" 2>&1; then
            echo "Accepted $change catalog helper in $lane build" >&2
            exit 1
        fi
        verify_compiler_diagnostic "$log" "^e: Reflekt runtime mismatch[.] $reason function io[.]heapy[.]reflekt[.]portable[.]generatedEntry[.]"
        if [[ "$lane" = incremental ]]; then
            verify_recompiled library/Catalog app/QueryLocal app/QueryExternal
        fi
    done
    cp "$catalog" "$local_catalog"
    run "$change-restored" -PlocalCatalog
    for suffix in txt bytecode; do
        diff -u "$folder/local-catalog.$suffix" "$folder/$change-restored.$suffix"
    done
done
