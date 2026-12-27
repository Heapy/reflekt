#!/usr/bin/env bash
# A private overload can invalidate a literal. For a frozen consumer the library itself must choose the constructor.
set -euo pipefail
cd "$(dirname "$0")/.."
version=${1:-2.5.0}
[[ "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || exit 2
case ${2:-all} in
    module|dsl|factory|dependency|all) ;;
    *) echo "Unknown constructor edit sequence $2" >&2; exit 2 ;;
esac
folder=build/constructor-history-$version
src=$folder/construction/src/main/kotlin
lib=$folder/lib/src/main/kotlin/Payload.kt
python3 integration/sync_consumer.py "$folder"
mkdir -p "$src"
echo 'include("construction")' >> "$folder/settings.gradle.kts"
cat > "$folder/construction/build.gradle.kts" <<'GRADLE'
plugins {
    kotlin("jvm")
    id("io.heapy.reflekt")
    application
}
dependencies {
    implementation(project(":lib"))
    implementation(project(":foreign"))
}
application { mainClass = "query.QueryKt" }
reflekt {
    dsl.set(true)
    fallback.set(false)
    mode.set(providers.gradleProperty("mode").map { io.heapy.reflekt.ReflectionMode.valueOf(it) }
        .orElse(io.heapy.reflekt.ReflectionMode.HYBRID))
}
GRADLE
echo 'package api; class Sentinel' > "$src/Sentinel.kt"
echo 'package plain; class Plain(val n: Int = 9)' > "$folder/foreign/src/main/kotlin/Plain.kt"

gradle() {
    local tag=$1
    shift
    touch "$folder/started"
    ./gradlew -p "$folder" -Pcompiler="$version" -Pkotlin.incremental=true --no-build-cache --console=plain \
        "$@" > "$folder/$tag.log" 2>&1
}
build() {
    gradle "$@" || { tail -60 "$folder/$1.log" >&2; exit 1; }
}
run() {
    build "$@" :construction:run
    grep '^state ' "$folder/$1.log" | tee "$folder/$1.txt"
}
assert_incremental() {
    local reports=("$folder"/build/reports/kotlin-build/*.txt)
    local report=${reports[${#reports[@]}-1]}
    if [[ ! "$report" -nt "$folder/started" ]] || ! grep -Fq "construction/src/main/kotlin/$1.kt <-" "$report" ||
        grep -Eq 'Sentinel.kt <-|Non-incremental compilation' "$report" ||
        { [[ $1 == Query ]] && grep -Fq 'Model.kt <-' "$report"; }; then
        echo "Expected an incremental compilation of $1 without the unrelated file. See $report" >&2
        grep -E ' <-|incremental compilation' "$report" >&2 || true
        exit 1
    fi
}
model() {
    cat > "$src/Model.kt" <<KOTLIN
package api
class Model(val n: Int = 1) {
    companion object { var calls = 0 }
    init { calls++ }
    $1
}
KOTLIN
}
query() {
    cat > "$src/Query.kt" <<KOTLIN
package query
import api.Model
import io.heapy.reflekt.Reflekt
import kotlin.reflect.full.createInstance

fun main() {
    val result = try { ($1).n.toString() } catch (e: IllegalArgumentException) { e.javaClass.simpleName }
    println("state " + result + " calls=" + Model.calls)
}
KOTLIN
}
expect_ambiguity() {
    local tag=$1
    shift
    if gradle "$tag" "$@" :construction:compileKotlin; then
        echo "DSL accepted ambiguous constructors after $tag" >&2
        exit 1
    fi
    grep -E 'Query.kt.*Reflekt requires one public constructor with no required parameters for Model' "$folder/$tag.log"
}

ambiguous='private constructor(s: String = "", x: Long = 0) : this(2)'
case ${2:-all} in
    module|all)
        model ''
        query 'Model::class.createInstance()'
        run initial :construction:clean
        grep -Fxq 'state 1 calls=1' "$folder/initial.txt"
        model "$ambiguous"
        run changed
        assert_incremental Model
        run clean :construction:clean
        grep -Fxq 'state IllegalArgumentException calls=0' "$folder/clean.txt"
        diff -u "$folder/clean.txt" "$folder/changed.txt"
        echo '// Resolve the class from prior output.' >> "$src/Query.kt"
        run binary
        assert_incremental Query
        diff -u "$folder/clean.txt" "$folder/binary.txt"
        model 'private constructor(s: String, x: Long = 0) : this(2)'
        run restored
        assert_incremental Model
        diff -u "$folder/initial.txt" "$folder/restored.txt"
        ;;&
    dsl|all)
        model ''
        query 'Reflekt.createInstance<Model>()'
        run dsl :construction:clean
        grep -Fxq 'state 1 calls=1' "$folder/dsl.txt"
        model "$ambiguous"
        expect_ambiguity dsl-changed
        assert_incremental Model
        expect_ambiguity dsl-clean :construction:clean
        query 'Model::class.createInstance()'
        run owner :construction:clean
        grep -Fxq 'state IllegalArgumentException calls=0' "$folder/owner.txt"
        query 'Reflekt.createInstance<Model>()'
        expect_ambiguity dsl-binary
        assert_incremental Query
        model ''
        run recovered
        diff -u "$folder/dsl.txt" "$folder/recovered.txt"
        ;;&
    factory|all)
        model ''
        query 'Reflekt.constructor<Model, (Int) -> Model>()(7)'
        run unique :construction:clean -Pmode=STRICT
        grep -Fxq 'state 7 calls=1' "$folder/unique.txt"
        model 'constructor(n: Number) : this(n.toInt())'
        run overlap -Pmode=STRICT
        assert_incremental Model
        run overlap-clean :construction:clean -Pmode=STRICT
        grep -Fxq 'state IllegalArgumentException calls=0' "$folder/overlap-clean.txt"
        diff -u "$folder/overlap-clean.txt" "$folder/overlap.txt"
        echo '// Resolve both public constructors from the previous compilation.' >> "$src/Query.kt"
        run overlap-binary -Pmode=STRICT
        assert_incremental Query
        diff -u "$folder/overlap-clean.txt" "$folder/overlap-binary.txt"
        model ''
        run unique-restored -Pmode=STRICT
        assert_incremental Model
        diff -u "$folder/unique.txt" "$folder/unique-restored.txt"
        run unique-disabled -Pmode=STRICT -PdisabledOptimizations=DIRECT_INVOCATION
        diff -u "$folder/unique.txt" "$folder/unique-disabled.txt"
        ;;&
    dependency|all)
        cat > "$src/Query.kt" <<'KOTLIN'
package query
import api.Payload
import api.Switch
import api.Failure
import io.heapy.reflekt.Reflekt
import plain.Plain
import kotlin.reflect.full.createInstance

fun main() {
    check(runCatching { Class.forName("kotlin.reflect.jvm.internal.KClassImpl") }.isFailure)
    check(Plain::class.createInstance().n == 9 && Reflekt.createInstance<Plain>().n == 9)
    check(Reflekt.constructor<Plain, (Int) -> Plain>()(42).n == 42)
    check(java.util.Date::class.createInstance().javaClass == java.util.Date::class.java)
    val first = Payload::class.createInstance()
    val second = Reflekt.createInstance<Payload>()
    val switch = try { Switch::class.createInstance().n.toString() }
        catch (e: IllegalArgumentException) { e.javaClass.simpleName }
    val failure = runCatching { Failure::class.createInstance() }.exceptionOrNull()
    check(failure is java.lang.reflect.InvocationTargetException && failure.cause is IllegalStateException)
    check(Failure.calls == 1)
    println("state " + first.label + " " + second.label + " calls=" + Payload.calls + " switch=" + switch + "/" + Switch.calls)
}
KOTLIN
        payload() {
            cat > "$lib" <<KOTLIN
package api
class Payload(val label: String = "$1"$2) {
    companion object { var calls = 0 }
    init { calls++ }
}
class Switch(val n: Int = 1) {
    companion object { var calls = 0 }
    init { calls++ }
    $3
}
class Failure {
    companion object { var calls = 0 }
    init { calls++; error("target") }
}
KOTLIN
        }
        payload a '' ''
        build installed :construction:clean :construction:installDist
        installed=$folder/construction/build/install/construction
        "$installed/bin/construction" > "$folder/before.txt"
        grep -Fx 'state a a calls=2 switch=1/1' "$folder/before.txt"
        cp "$installed/lib/lib.jar" "$folder/original.jar"
        payload b ', val size: Int = 0' "$ambiguous"
        build swapped :lib:jar
        cp "$folder/lib/build/libs/lib.jar" "$installed/lib/lib.jar"
        "$installed/bin/construction" > "$folder/frozen.txt"
        grep -Fx 'state b b calls=2 switch=IllegalArgumentException/0' "$folder/frozen.txt"
        cp "$folder/original.jar" "$installed/lib/lib.jar"
        "$installed/bin/construction" > "$folder/downgraded.txt"
        diff -u "$folder/before.txt" "$folder/downgraded.txt"
        run rebuilt :construction:clean
        diff -u "$folder/rebuilt.txt" "$folder/frozen.txt"
        run disabled -PdisabledOptimizations=DIRECT_INVOCATION
        diff -u "$folder/rebuilt.txt" "$folder/disabled.txt"
        ;;
esac
