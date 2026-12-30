#!/usr/bin/env bash
# A private overload can invalidate a literal. For a frozen consumer the library itself must choose the constructor.
set -euo pipefail
cd "$(dirname "$0")/.."
version=${1:-2.5.0}
[[ "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || exit 2
case ${2:-all} in
    module|dsl|factory|dependency|plain|eligibility|incomplete|parents|java-parents|recovery|friends|direct|all) ;;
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
    fallback.set(providers.gradleProperty("fullRuntime").isPresent)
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
    grep -E '^(state|annotations) ' "$folder/$1.log" | tee "$folder/$1.txt"
}
assert_incremental() {
    local reports=("$folder"/build/reports/kotlin-build/*.txt)
    local report=${reports[${#reports[@]}-1]} changed expected
    [[ "$report" -nt "$folder/started" ]] || { echo "Missing fresh Kotlin build report" >&2; exit 1; }
    changed=$(sed -nE 's|^ *([^/]+)/src/main/kotlin/([^ ]+) <-.*|\1/\2|p
        s|^ *([^/]+)/src/test/kotlin/([^ ]+) <-.*|\1/test/\2|p' "$report" | sort -u)
    expected=$(printf '%s.kt\n' "$@" | sed -E 's|^([^/]+)$|construction/\1|' | sort -u)
    if [[ "$changed" != "$expected" ]] || grep -Fq 'Non-incremental compilation' "$report"; then
        echo "Expected only $* to recompile. See $report" >&2
        grep -E ' <-|incremental compilation' "$report" >&2 || true
        exit 1
    fi
}
factory_path() {
    local tag=$1 expected=$2 actual=unknown
    javap -p -c "$folder/construction/build/classes/kotlin/main/query/QueryKt"*.class > "$folder/$tag.bytecode"
    if grep -Fq 'io/heapy/reflekt/ReflektKt.constructorFor:' "$folder/$tag.bytecode"; then
        actual=lookup
    fi
    if grep -Fq 'api/Model."<init>":(I)V' "$folder/$tag.bytecode"; then
        if [[ $actual == lookup ]]; then actual=mixed; else actual=direct; fi
    fi
    if [[ $actual != "$expected" ]]; then
        echo "$tag expected $expected factory path, got $actual" >&2
        exit 1
    fi
}
check_disabled() {
    local tag=$1 expected=$2 enabled=$3
    shift 3
    factory_path "$tag-enabled" "$enabled"
    # Changing the plugin options forces a rebuild. A subsequent source edit must be incremental.
    run "$tag" "$@" -PdisabledOptimizations=DIRECT_INVOCATION
    diff -u "$folder/$expected.txt" "$folder/$tag.txt"
    factory_path "$tag" lookup
    echo '// Resolve constructors from the existing outputs.' >> "$src/Query.kt"
    run "$tag-edited" "$@" -PdisabledOptimizations=DIRECT_INVOCATION
    assert_incremental Query
    diff -u "$folder/$expected.txt" "$folder/$tag-edited.txt"
    factory_path "$tag-edited" lookup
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
    incomplete|all)
        # An application compiled for a known constructor must never ask Full to pick
        # an overload behind the back of a provider with missing constructor data.
        cat > "$src/Query.kt" <<'KOTLIN'
package query
import io.heapy.reflekt.Reflekt
import io.heapy.reflekt.index.*
import io.heapy.reflekt.model.CLASS_CONCRETE
import io.heapy.reflekt.model.ClassOperation
import io.heapy.reflekt.runtime.indexedClassValue
import java.util.ServiceLoader
import kotlin.reflect.full.createInstance
import plain.Plain

fun main() {
    val format = ServiceLoader.load(ReflektIndex::class.java).first().formatVersion()
    installReflektIndex(object : ReflektIndex {
        override fun formatVersion() = format
        override fun register(sink: IndexSink) {
            sink.addType(Plain::class, "", "", null, CLASS_CONCRETE, null) {}
        }
    })
    // Explicit dynamic resolution is the positive control for a working fallback.
    check((indexedClassValue(Plain::class, ClassOperation.CREATE_INSTANCE) as Plain).n == 9)
    val create = runCatching { Plain::class.createInstance() }
    val factory = runCatching { Reflekt.constructor<Plain, (Int) -> Plain>()(3) }
    val errors = listOf(create, factory).map { it.exceptionOrNull() }
    println("state " + errors.map { it?.javaClass?.name })
    check(errors.all { it?.message == "Incomplete Reflekt constructor metadata for class plain.Plain" })
}
KOTLIN
        build incomplete :construction:clean :construction:installDist -Pmode=STRICT -PfullRuntime
        installed=$folder/construction/build/install/construction
        "$installed/bin/construction" > "$folder/incomplete.txt"
        grep -Fx 'state [java.lang.LinkageError, java.lang.LinkageError]' "$folder/incomplete.txt"
        ;;&
    eligibility|all)
        # Both declarations have the same JVM constructor (Lapi/Outer;)V. Only the inner
        # form captures the generic owner, so a frozen raw result type no longer matches.
        cat >> "$folder/foreign/build.gradle.kts" <<'GRADLE'
val reflectOracle = configurations.create("reflectOracle")
dependencies {
    compileOnly(kotlin("reflect"))
    add(reflectOracle.name, kotlin("reflect"))
    add(reflectOracle.name, "io.heapy.reflekt:reflekt-fallback:2.0.0-SNAPSHOT")
}
tasks.register<Sync>("installOracle") {
    from(reflectOracle)
    include("kotlin-reflect-*.jar", "reflekt-fallback-*.jar")
    into(layout.buildDirectory.dir("oracle"))
}
GRADLE
        cat > "$folder/foreign/src/main/kotlin/OwnerOracle.kt" <<'KOTLIN'
package oracle
import kotlin.reflect.full.createInstance

fun main() {
    val type = Class.forName("api.Outer\$Item").kotlin
    val error = runCatching { type.createInstance() }.exceptionOrNull()
    val ctor = type.constructors.single()
    check(ctor.parameters.size == 1 && ctor.returnType.arguments.size == if (type.isInner) 1 else 0)
    println("create " + error?.javaClass?.name)
}
KOTLIN
        cat > "$src/Query.kt" <<'KOTLIN'
package query
import api.Outer
import api.Calls
import io.heapy.reflekt.Reflekt
import kotlin.reflect.full.createInstance

fun main() {
    val loader = Thread.currentThread().contextClassLoader
    val fallback = java.lang.Boolean.getBoolean("withFallback")
    check((loader.getResource("kotlin/reflect/jvm/internal/KClassImpl.class") != null) == fallback)
    check((loader.getResource("io/heapy/reflekt/fallback/FullFallback.class") != null) == fallback)
    val existing = Outer.Item(Outer<Int>())
    check(Calls.count == 1 && existing.value == 1)
    val error = runCatching { Outer.Item::class.createInstance() }.exceptionOrNull()
    println("create " + error?.javaClass?.name)
    check(Calls.count == 1)
    val factory = runCatching { Reflekt.constructor<Outer.Item, (Outer<*>) -> Outer.Item>()(Outer<Int>()) }
    println("factory " + (factory.exceptionOrNull()?.javaClass?.name ?: factory.getOrThrow().value) + "/" + Calls.count)
}
KOTLIN
        owner() {
            cat > "$lib" <<KOTLIN
package api
object Calls { var count = 0 }
class Outer<T> {
    $1 { val value = ++Calls.count }
}
KOTLIN
        }
        run_both() {
            "$installed/bin/construction" > "$folder/$1.txt"
            java -DwithFallback=true -cp "$installed/lib/*:$folder/foreign/build/oracle/*" query.QueryKt > "$folder/$1-with-fallback.txt"
            diff -u "$folder/$1.txt" "$folder/$1-with-fallback.txt"
        }
        check_owner() {
            run_both "$1"
            java -cp "$installed/lib/*:$folder/foreign/build/oracle/*" oracle.OwnerOracleKt > "$folder/$1-full.txt"
            grep -Fxq 'create java.lang.IllegalArgumentException' "$folder/$1-full.txt"
            grep '^create ' "$folder/$1.txt" | diff -u "$folder/$1-full.txt" -
            grep -Fx "factory $2" "$folder/$1.txt"
        }
        owner 'class Item(owner: Outer<*>)'
        build owner-strict :construction:clean :construction:installDist :foreign:installOracle -Pmode=STRICT
        installed=$folder/construction/build/install/construction
        check_owner owner-static '2/2'
        cp "$installed/lib/lib.jar" "$folder/owner.jar"
        owner 'inner class Item'
        build owner-swap :lib:jar
        assert_incremental lib/Payload
        cp "$folder/lib/build/libs/lib.jar" "$installed/lib/lib.jar"
        check_owner owner-inner 'java.lang.IllegalArgumentException/1'
        cp "$folder/owner.jar" "$installed/lib/lib.jar"
        check_owner owner-restored '2/2'
        # Change only the declaring class or constructor modifiers. The application and
        # the ordinary Full program stay byte-for-byte unchanged across both JAR swaps.
        echo 'dependencies { compileOnly(project(":lib")) }' >> "$folder/foreign/build.gradle.kts"
        cat > "$src/Query.kt" <<'KOTLIN'
package query
import api.*
import kotlin.reflect.full.createInstance

private inline fun probe(name: String, block: () -> Any) {
    Events.trace = ""
    val result = try { block(); "ok" } catch (e: Throwable) {
        (if (e.javaClass.name == "kotlin.reflect.full.IllegalCallableAccessException") e.cause!! else e).javaClass.name
    }
    println("$name $result [${Events.trace}]")
}
fun main() {
    probe("empty") { Zero::class.createInstance() }
    probe("optional") { Optional::class.createInstance() }
    probe("required") { Required::class.createInstance() }
    probe("overload") { Ambiguous::class.createInstance() }
    probe("hiddenZero") { HiddenZero::class.createInstance() }
    probe("hiddenOptional") { HiddenOptional::class.createInstance() }
    probe("privateOptional") { PrivateOptional::class.createInstance() }
    probe("sealedZero") { SealedZero::class.createInstance() }
    probe("sealedOptional") { SealedOptional::class.createInstance() }
    probe("protected") { Guarded::class.createInstance() }
    probe("protectedEmpty") { GuardedEmpty::class.createInstance() }
    probe("private") { Secret::class.createInstance() }
    // The DSL accepts only public constructors on concrete classes. Supply all arguments explicitly.
    probe("factoryOptional") { io.heapy.reflekt.Reflekt.constructor<Optional, (Int) -> Optional>()(5) }
    probe("factorySealed") { io.heapy.reflekt.Reflekt.constructor<SealedOptional, (Int) -> SealedOptional>()(5) }
    probe("factoryGuarded") { io.heapy.reflekt.Reflekt.constructor<Guarded, (Int) -> Guarded>()(5) }
}
KOTLIN
        oracle=$folder/foreign/src/main/kotlin/ShapeOracle.kt
        sed -e 's/^package query$/package oracle/' -e '/probe("factory/d' "$src/Query.kt" > "$oracle"
        shapes() {
            cat > "$lib" <<KOTLIN
package api

object Events {
    var trace = ""
    fun value(): Int { trace += "D"; return 1 }
}
$1 class Zero { init { Events.trace += "Z" } }
$1 class Optional(val value: Int = Events.value()) { init { Events.trace += "O" } }
$1 class Required(val value: Int) { init { Events.trace += "R" } }
$1 class Ambiguous(val value: Int = 0) {
    constructor(other: String = "") : this(other.length)
    init { Events.trace += "A" }
}
$1 class HiddenZero $2 constructor()
$1 class HiddenOptional $2 constructor(val value: Int = Events.value())
$1 class PrivateOptional $3 constructor(val value: Int = Events.value())
$4 class SealedZero
$4 class SealedOptional(val value: Int = Events.value())
open class Guarded $2 constructor(val value: Int = Events.value()) { init { Events.trace += "G" } }
open class GuardedEmpty $2 constructor() { init { Events.trace += "E" } }
class Secret $3 constructor(val value: Int = Events.value()) { init { Events.trace += "S" } }
KOTLIN
        }
        # Full and Reflekt share lib.jar. Check that the swap actually selected the new declarations.
        cat > "$folder/concrete.txt" <<'EXPECTED'
empty ok [Z]
optional ok [DO]
required java.lang.IllegalArgumentException []
overload java.lang.IllegalArgumentException []
hiddenZero ok []
hiddenOptional ok [D]
privateOptional ok [D]
sealedZero ok []
sealedOptional ok [D]
protected ok [DG]
protectedEmpty ok [E]
private ok [DS]
factoryOptional ok [O]
factorySealed ok []
factoryGuarded ok [G]
EXPECTED
        cat > "$folder/abstract.txt" <<'EXPECTED'
empty java.lang.InstantiationException []
optional java.lang.InstantiationException []
required java.lang.IllegalArgumentException []
overload java.lang.IllegalArgumentException []
hiddenZero java.lang.IllegalAccessException []
hiddenOptional java.lang.InstantiationException []
privateOptional java.lang.IllegalAccessException []
sealedZero java.lang.IllegalAccessException []
sealedOptional java.lang.InstantiationException []
protected ok [DG]
protectedEmpty java.lang.IllegalAccessException []
private java.lang.IllegalAccessException []
factoryOptional java.lang.IllegalArgumentException []
factorySealed java.lang.IllegalArgumentException []
factoryGuarded java.lang.IllegalArgumentException []
EXPECTED
        check_shapes() {
            run_both "$1"
            diff -u "$folder/$2.txt" "$folder/$1.txt"
            java -cp "$installed/lib/*:$folder/foreign/build/oracle/*" oracle.ShapeOracleKt > "$folder/$1-full.txt"
            grep -v '^factory' "$folder/$1.txt" | diff -u "$folder/$1-full.txt" -
        }
        shapes open public public open
        build shapes-before :construction:clean :construction:installDist :foreign:installOracle -Pmode=STRICT
        check_shapes shapes-before concrete
        cp "$installed/lib/lib.jar" "$folder/concrete.jar"
        shapes abstract protected private sealed
        build shapes-swap :lib:jar
        assert_incremental lib/Payload
        cp "$folder/lib/build/libs/lib.jar" "$installed/lib/lib.jar"
        check_shapes shapes-swap abstract
        cp "$folder/concrete.jar" "$installed/lib/lib.jar"
        check_shapes shapes-restored concrete
        diff -u "$folder/shapes-before.txt" "$folder/shapes-restored.txt"
        mv "$oracle" "$folder/ShapeOracle.kt"
        ;;&
    module|all)
        model ''
        query 'Model::class.createInstance()'
        run initial :construction:clean
        grep -Fxq 'state 1 calls=1' "$folder/initial.txt"
        model "$ambiguous"
        run changed
        assert_incremental Model Query
        run clean :construction:clean
        grep -Fxq 'state IllegalArgumentException calls=0' "$folder/clean.txt"
        diff -u "$folder/clean.txt" "$folder/changed.txt"
        echo '// Resolve the class from prior output.' >> "$src/Query.kt"
        run binary
        assert_incremental Query
        diff -u "$folder/clean.txt" "$folder/binary.txt"
        model 'private constructor(s: String, x: Long = 0) : this(2)'
        run restored
        assert_incremental Model Query
        diff -u "$folder/initial.txt" "$folder/restored.txt"
        ;;&
    dsl|all)
        model ''
        query 'Reflekt.createInstance<Model>()'
        run dsl :construction:clean
        grep -Fxq 'state 1 calls=1' "$folder/dsl.txt"
        model "$ambiguous"
        expect_ambiguity dsl-changed
        assert_incremental Model Query
        expect_ambiguity dsl-clean :construction:clean
        query 'Model::class.createInstance()'
        run owner :construction:clean
        grep -Fxq 'state IllegalArgumentException calls=0' "$folder/owner.txt"
        query 'Reflekt.createInstance<Model>()'
        expect_ambiguity dsl-binary
        assert_incremental Query
        model ''
        run recovered
        assert_incremental Model Query
        diff -u "$folder/dsl.txt" "$folder/recovered.txt"
        ;;&
    factory|all)
        model ''
        query 'Reflekt.constructor<Model, (Int) -> Model>()(7)'
        run unique :construction:clean -Pmode=STRICT
        grep -Fxq 'state 7 calls=1' "$folder/unique.txt"
        model 'constructor(n: Number) : this(n.toInt())'
        run overlap -Pmode=STRICT
        assert_incremental Model Query
        run overlap-clean :construction:clean -Pmode=STRICT
        grep -Fxq 'state IllegalArgumentException calls=0' "$folder/overlap-clean.txt"
        diff -u "$folder/overlap-clean.txt" "$folder/overlap.txt"
        echo '// Resolve both public constructors from the previous compilation.' >> "$src/Query.kt"
        run overlap-binary -Pmode=STRICT
        assert_incremental Query
        diff -u "$folder/overlap-clean.txt" "$folder/overlap-binary.txt"
        model ''
        run unique-restored -Pmode=STRICT
        assert_incremental Model Query
        diff -u "$folder/unique.txt" "$folder/unique-restored.txt"
        check_disabled unique-disabled unique direct -Pmode=STRICT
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
import api.Tag
import api.Named
import kotlin.reflect.KClass
import kotlin.reflect.full.findAnnotation

@Tag
@Named("explicit")
class Tagged

@Tag("explicit")
class Explicit

fun dynamic(owner: KClass<*>): String = owner.findAnnotation<Tag>()!!.label

fun annotationValues(): String {
    val direct = Tagged::class.annotations.filterIsInstance<Tag>().single()
    val named = Tagged::class.findAnnotation<Named>()!!
    check(named.name == "explicit" && dynamic(Explicit::class) == "explicit")
    return listOf(direct.label, dynamic(Tagged::class), named.value, direct.codes.single(),
        direct.choice.name, direct.type.simpleName, direct.nested.text, direct.elements.single().text).joinToString("/")
}

fun main() {
    check(runCatching { Class.forName("kotlin.reflect.jvm.internal.KClassImpl") }.isFailure)
    check(Plain::class.createInstance().n == 9 && Reflekt.createInstance<Plain>().n == 9)
    check(Reflekt.constructor<Plain, (Int) -> Plain>()(42).n == 42)
    check(java.util.Date::class.createInstance().javaClass == java.util.Date::class.java)
    println("annotations " + annotationValues())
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
enum class Choice { a, b }
class a
class b
annotation class Nested(val text: String)
annotation class Tag(
    val label: String = "$1", val codes: IntArray = [$4], val choice: Choice = Choice.$1,
    val type: kotlin.reflect.KClass<*> = $1::class, val nested: Nested = Nested("$1"),
    val elements: Array<Nested> = [Nested("$1")],
)
annotation class Named(val name: String, val value: String = "$1")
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
        payload a '' '' 1
        build installed :construction:clean :construction:installDist
        installed=$folder/construction/build/install/construction
        "$installed/bin/construction" > "$folder/before.txt"
        grep -Fx 'annotations a/a/a/1/a/a/a/a' "$folder/before.txt"
        grep -Fx 'state a a calls=2 switch=1/1' "$folder/before.txt"
        cp "$installed/lib/lib.jar" "$folder/original.jar"
        payload b ', val size: Int = 0' "$ambiguous" 2
        build swapped :lib:jar
        assert_incremental lib/Payload
        cp "$folder/lib/build/libs/lib.jar" "$installed/lib/lib.jar"
        "$installed/bin/construction" > "$folder/frozen.txt"
        grep -Fx 'annotations b/b/b/2/b/b/b/b' "$folder/frozen.txt"
        grep -Fx 'state b b calls=2 switch=IllegalArgumentException/0' "$folder/frozen.txt"
        cp "$folder/original.jar" "$installed/lib/lib.jar"
        "$installed/bin/construction" > "$folder/downgraded.txt"
        diff -u "$folder/before.txt" "$folder/downgraded.txt"
        run switched
        assert_incremental Query
        diff -u "$folder/frozen.txt" "$folder/switched.txt"
        run rebuilt :construction:clean
        diff -u "$folder/rebuilt.txt" "$folder/frozen.txt"
        # A dependency factory must retain the linked lookup even with direct invocations enabled.
        check_disabled disabled rebuilt lookup
        ;;&
    plain|all)
        cat >> "$folder/foreign/build.gradle.kts" <<'GRADLE'
val full = configurations.create("full")
dependencies {
    compileOnly(kotlin("reflect"))
    add(full.name, kotlin("reflect"))
}
tasks.register<JavaExec>("oracle") {
    classpath = sourceSets.main.get().runtimeClasspath + full
    mainClass.set("oracle.OracleKt")
}
GRADLE
        cat > "$folder/foreign/src/main/kotlin/Other.kt" <<'KOTLIN'
package plain
class Required(val name: String)
class Protected(val n: Int = 0) { protected constructor(s: String = "") : this(1) }
class Internal(val n: Int = 0) { internal constructor(s: String = "") : this(1) }
class Public(val n: Int = 0) { constructor(s: String = "") : this(1) }
KOTLIN
        plain() {
            cat > "$folder/foreign/src/main/kotlin/Plain.kt" <<KOTLIN
package plain
${2:-class} Plain(val n: Int = 9) {
    companion object { var calls = 0 }
    init { calls++ }
    $1
}
KOTLIN
        }
        cat > "$src/Query.kt" <<'KOTLIN'
package query
import plain.*
import kotlin.reflect.full.createInstance
fun main() {
    check(runCatching { Class.forName("kotlin.reflect.jvm.internal.KClassImpl") }.isFailure)
    check(System.getProperty("java.class.path").split(java.io.File.pathSeparator).none {
        java.io.File(it, "io/heapy/reflekt/generated/constructors").isDirectory
    })
    check(runCatching { Required::class.createInstance() }.exceptionOrNull() is IllegalArgumentException)
    check(runCatching { Protected::class.createInstance() }.exceptionOrNull() is IllegalArgumentException)
    check(runCatching { Internal::class.createInstance() }.exceptionOrNull() is IllegalArgumentException)
    check(runCatching { Public::class.createInstance() }.exceptionOrNull() is IllegalArgumentException)
    val result = try { Plain::class.createInstance().n.toString() }
        catch (e: IllegalArgumentException) { e.javaClass.simpleName }
    println("state " + result + " calls=" + Plain.calls)
}
KOTLIN
        sed -e 's/^package query/package oracle/' -e 's/\.isFailure)/.isSuccess)/' -e 's/"state /"oracle /' \
            "$src/Query.kt" > "$folder/foreign/src/main/kotlin/Oracle.kt"
        compare_plain() {
            run "$@" :foreign:oracle
            sed -n 's/^oracle /state /p' "$folder/$1.log" > "$folder/$1-full.txt"
            diff -u "$folder/$1-full.txt" "$folder/$1.txt"
        }
        plain ''
        compare_plain plain :construction:clean
        grep -Fxq 'state 9 calls=1' "$folder/plain.txt"
        plain 'private constructor(s: String = "") : this(1)'
        compare_plain plain-added
        assert_incremental Query foreign/Plain
        compare_plain plain-clean :construction:clean
        grep -Fxq 'state IllegalArgumentException calls=0' "$folder/plain-clean.txt"
        diff -u "$folder/plain-clean.txt" "$folder/plain-added.txt"
        plain 'private constructor(s: String = "") : this(2)'
        compare_plain plain-body
        assert_incremental foreign/Plain
        diff -u "$folder/plain-clean.txt" "$folder/plain-body.txt"
        plain 'private constructor(s: String = "") : this(2); private val detail = 3'
        compare_plain plain-property
        assert_incremental foreign/Plain
        diff -u "$folder/plain-clean.txt" "$folder/plain-property.txt"
        plain 'private constructor(s: String) : this(2)'
        compare_plain plain-restored
        assert_incremental Query foreign/Plain
        diff -u "$folder/plain.txt" "$folder/plain-restored.txt"

        # A value class owns only a private JVM <init>. Public Kotlin constructors use static factories.
        inline_owner() { plain "$1" '@JvmInline value class'; }
        inline_owner ''
        # Full 2.4 and 2.5 cannot call a value-class default stub. Use the plain result for
        # successful construction, and compare ambiguity with Full before invocation.
        run inline-owner :construction:clean
        diff -u "$folder/plain.txt" "$folder/inline-owner.txt"
        query_class=$folder/construction/build/classes/kotlin/main/query/QueryKt.class
        cp "$query_class" "$folder/inline-owner.class"
        inline_owner 'private constructor(s: String = "") : this(1)'
        compare_plain inline-owner-added
        assert_incremental Query foreign/Plain
        cp "$query_class" "$folder/inline-owner-added.class"
        compare_plain inline-owner-clean :construction:clean
        cmp "$query_class" "$folder/inline-owner-added.class"
        diff -u "$folder/plain-clean.txt" "$folder/inline-owner-clean.txt"
        diff -u "$folder/inline-owner-clean.txt" "$folder/inline-owner-added.txt"
        inline_owner 'private constructor(s: String = "") : this(2)'
        compare_plain inline-owner-body
        assert_incremental foreign/Plain
        diff -u "$folder/inline-owner-clean.txt" "$folder/inline-owner-body.txt"
        inline_owner ''
        run inline-owner-restored
        assert_incremental Query foreign/Plain
        cmp "$query_class" "$folder/inline-owner.class"
        diff -u "$folder/inline-owner.txt" "$folder/inline-owner-restored.txt"

        # Only the secondary constructor is public in Kotlin. Its JVM implementation
        # is private and the two public bridges are synthetic, with no public <init>().
        plain_value() {
            cat > "$folder/foreign/src/main/kotlin/Plain.kt" <<KOTLIN
package plain
@JvmInline value class Code(val value: Int)
class Plain private constructor(val n: Code, marker: Boolean) {
    constructor(n: Code = Code(9)) : this(n, true)
    companion object { var calls = 0 }
    init { calls++ }
    $1
}
KOTLIN
        }
        for file in "$src/Query.kt" "$folder/foreign/src/main/kotlin/Oracle.kt"; do
            sed 's/().n.toString()/().n.value.toString()/' "$file" > "$file.tmp"
            mv "$file.tmp" "$file"
        done
        plain_value ''
        compare_plain value :construction:clean
        diff -u "$folder/plain.txt" "$folder/value.txt"
        plain_value 'private constructor() : this(Code(1), false)'
        compare_plain value-added
        assert_incremental Query foreign/Plain
        compare_plain value-clean :construction:clean
        diff -u "$folder/plain-clean.txt" "$folder/value-clean.txt"
        diff -u "$folder/value-clean.txt" "$folder/value-added.txt"
        plain_value 'private constructor(s: String, n: Int = 0) : this(Code(n), false)'
        compare_plain value-required
        assert_incremental Query foreign/Plain
        diff -u "$folder/value.txt" "$folder/value-required.txt"
        # Change only a default flag, leaving both JVM constructor descriptors intact.
        plain_value 'private constructor(s: String = "", n: Int = 0) : this(Code(n), false)'
        compare_plain value-default
        assert_incremental Query foreign/Plain
        diff -u "$folder/value-clean.txt" "$folder/value-default.txt"
        plain_value ''
        compare_plain value-restored
        assert_incremental Query foreign/Plain
        diff -u "$folder/value.txt" "$folder/value-restored.txt"
        ;;&
    java-parents|all)
        # Source Java edits invalidate class lookups directly. A classpath snapshot propagates member changes.
        echo 'reflekt { indexIncludes.set(setOf("api.Sentinel", "api.IndexedLeaf")) }' >> "$folder/construction/build.gradle.kts"
        java_src=$folder/construction/src/main/java/api
        mkdir -p "$java_src"
        java_root() { echo "package api; public class JavaRoot { $1 }" > "$java_src/JavaRoot.java"; }
        echo 'package api; public class JavaBridge extends JavaRoot {}' > "$java_src/JavaBridge.java"
        echo 'package api; class IndexedLeaf : JavaBridge()' > "$src/IndexedLeaf.kt"
        echo 'package api; class LiteralLeaf : JavaBridge()' > "$src/LiteralLeaf.kt"
        cat > "$src/Query.kt" <<'KOTLIN'
package query
import api.*
import kotlin.reflect.full.memberFunctions
fun main() {
    check(runCatching { Class.forName("kotlin.reflect.jvm.internal.KClassImpl") }.isFailure)
    val indexed = IndexedLeaf::class.memberFunctions
    val literal = LiteralLeaf::class.memberFunctions
    val value = indexed.singleOrNull { it.name == "added" }?.call(IndexedLeaf())
    println("state " + literal.map { it.name }.sorted() + "/" + indexed.map { it.name }.sorted() + "/" + value)
}
KOTLIN
        java_rows() {
            run "$@"
            shasum -a 256 "$folder/construction/build/classes/kotlin/main/query/QueryKt"*.class \
                "$folder/construction/build/classes/kotlin/main/api/ReflektIndex_"*.class \
                | LC_ALL=C sort > "$folder/$1.sha"
        }
        java_root ''
        java_rows java-source :construction:clean
        grep -Fxq 'state [equals, hashCode, toString]/[equals, hashCode, toString]/null' "$folder/java-source.txt"
        java_root 'public int added() { return 7; }'
        java_rows java-source-added
        assert_incremental IndexedLeaf Query
        java_rows java-source-clean :construction:clean
        grep -Fxq 'state [added, equals, hashCode, toString]/[added, equals, hashCode, toString]/7' "$folder/java-source-clean.txt"
        diff -u "$folder/java-source-clean.txt" "$folder/java-source-added.txt"
        diff -u "$folder/java-source-clean.sha" "$folder/java-source-added.sha"
        java_root 'public int added() { return 8; }'
        java_rows java-source-body
        assert_incremental IndexedLeaf Query
        sed 's|/7$|/8|' "$folder/java-source-clean.txt" | diff -u - "$folder/java-source-body.txt"
        diff -u "$folder/java-source-clean.sha" "$folder/java-source-body.sha"
        java_root ''
        java_rows java-source-restored
        assert_incremental IndexedLeaf Query
        diff -u "$folder/java-source.txt" "$folder/java-source-restored.txt"
        diff -u "$folder/java-source.sha" "$folder/java-source-restored.sha"

        # A Kotlin root behind an unchanged Java source can change without invalidating either leaf.
        kotlin_root() { echo "package api; open class KotlinRoot { $1 }" > "$src/KotlinRoot.kt"; }
        echo 'package api; public class JavaBridge extends KotlinRoot {}' > "$java_src/JavaBridge.java"
        kotlin_root ''
        java_rows mixed-source :construction:clean
        diff -u "$folder/java-source.txt" "$folder/mixed-source.txt"
        kotlin_root 'fun added() = 7'
        java_rows mixed-added
        assert_incremental KotlinRoot IndexedLeaf Query
        java_rows mixed-clean :construction:clean
        diff -u "$folder/java-source-clean.txt" "$folder/mixed-clean.txt"
        diff -u "$folder/mixed-clean.txt" "$folder/mixed-added.txt"
        diff -u "$folder/mixed-clean.sha" "$folder/mixed-added.sha"
        kotlin_root 'fun added() = 8'
        java_rows mixed-body
        assert_incremental KotlinRoot
        diff -u "$folder/java-source-body.txt" "$folder/mixed-body.txt"
        diff -u "$folder/mixed-clean.sha" "$folder/mixed-body.sha"
        kotlin_root ''
        java_rows mixed-restored
        assert_incremental KotlinRoot IndexedLeaf Query
        diff -u "$folder/mixed-source.txt" "$folder/mixed-restored.txt"
        diff -u "$folder/mixed-source.sha" "$folder/mixed-restored.sha"

        # A binary Java root can change behind a Java source that never appears in Kotlin's subtype map.
        binary_src=$folder/foreign/src/main/java/api
        mkdir -p "$binary_src"
        binary_root() { echo "package api; public class BinaryRoot { $1 }" > "$binary_src/BinaryRoot.java"; }
        echo 'package api; public class JavaBridge extends BinaryRoot {}' > "$java_src/JavaBridge.java"
        binary_root ''
        java_rows binary-source :construction:clean
        diff -u "$folder/java-source.txt" "$folder/binary-source.txt"
        binary_root 'public int added() { return 7; }'
        java_rows binary-added
        assert_incremental IndexedLeaf Query
        java_rows binary-clean :construction:clean
        diff -u "$folder/java-source-clean.txt" "$folder/binary-clean.txt"
        diff -u "$folder/binary-clean.txt" "$folder/binary-added.txt"
        diff -u "$folder/binary-clean.sha" "$folder/binary-added.sha"
        binary_root 'public int added() { return 8; }'
        java_rows binary-body
        grep -Fxq '> Task :construction:compileKotlin UP-TO-DATE' "$folder/binary-body.log"
        diff -u "$folder/java-source-body.txt" "$folder/binary-body.txt"
        diff -u "$folder/binary-clean.sha" "$folder/binary-body.sha"
        binary_root ''
        java_rows binary-restored
        assert_incremental IndexedLeaf Query
        diff -u "$folder/binary-source.txt" "$folder/binary-restored.txt"
        diff -u "$folder/binary-source.sha" "$folder/binary-restored.sha"
        ;;&
    parents|all)
        cat >> "$folder/construction/build.gradle.kts" <<'GRADLE'
reflekt { indexIncludes.set(setOf("api.Sentinel")) }
GRADLE
        parent() {
            echo "package api; open class Base { $1 }" > "$src/Base.kt"
        }
        library_parent() {
            echo "package api; open class RemoteBase { $1 }" > "$lib"
        }
        parent ''
        library_parent ''
        echo 'package api; class Child : Base()' > "$src/Child.kt"
        echo 'package api; class Remote : RemoteBase()' > "$src/Remote.kt"
        cat > "$src/LocalQuery.kt" <<'KOTLIN'
package query
import api.Child
import kotlin.reflect.full.memberProperties
fun local() = Child::class.memberProperties.map { it.name }.sorted()
KOTLIN
        cat > "$src/RemoteQuery.kt" <<'KOTLIN'
package query
import api.Remote
import kotlin.reflect.full.memberProperties
fun remote() = Remote::class.memberProperties.map { it.name }.sorted()
KOTLIN
        cat > "$src/Query.kt" <<'KOTLIN'
package query
fun main() {
    check(runCatching { Class.forName("kotlin.reflect.jvm.internal.KClassImpl") }.isFailure)
    println("state " + local() + "/" + remote())
}
KOTLIN
        run parents :construction:clean
        grep -Fxq 'state []/[]' "$folder/parents.txt"
        parent 'val local get() = 0'
        run parents-local
        assert_incremental Base Child LocalQuery
        run parents-local-clean :construction:clean
        grep -Fxq 'state [local]/[]' "$folder/parents-local-clean.txt"
        diff -u "$folder/parents-local-clean.txt" "$folder/parents-local.txt"
        library_parent 'val added get() = 1'
        run parents-remote
        assert_incremental Remote RemoteQuery lib/Payload
        run parents-remote-clean :construction:clean
        grep -Fxq 'state [local]/[added]' "$folder/parents-remote-clean.txt"
        diff -u "$folder/parents-remote-clean.txt" "$folder/parents-remote.txt"
        parent ''
        library_parent ''
        run parents-restored
        assert_incremental Base Child LocalQuery Remote RemoteQuery lib/Payload
        diff -u "$folder/parents.txt" "$folder/parents-restored.txt"
        ;;&
    recovery|all)
        # Keep the three proofs in separate files. Recompiling one must not refresh another.
        echo 'reflekt { indexIncludes.set(setOf("api.Sentinel")) }' >> "$folder/construction/build.gradle.kts"
        java_src=$folder/foreign/src/main/java/api
        mkdir -p "$java_src"
        echo 'package api; public class JavaMid extends JavaBase {}' > "$java_src/JavaMid.java"
        echo 'package api; class KotlinLeaf : JavaMid()' > "$src/KotlinLeaf.kt"
        recover_sources() {
            echo "package api; internal class Hidden(val n: Int $1)" > "$src/Hidden.kt"
            echo "package plain; class Subject(val n: Int) { $2 fun unchanged() = $4 }" \
                > "$folder/foreign/src/main/kotlin/Subject.kt"
            echo "package api; public class JavaBase { $3 }" > "$java_src/JavaBase.java"
        }
        unresolved() { recover_sources '' 'constructor(n: Number) : this(n.toInt());' '' 0; }
        specialized() { recover_sources '= 7' '' "public int added() { return $1; }" "$1"; }
        cat > "$src/CreateProbe.kt" <<'KOTLIN'
package query
import kotlin.reflect.full.createInstance
fun createProbe() = try { api.Hidden::class.createInstance().n.toString() }
    catch (_: UnsupportedOperationException) { "unavailable" }
KOTLIN
        cat > "$src/FactoryProbe.kt" <<'KOTLIN'
package query
import io.heapy.reflekt.Reflekt
fun factoryProbe() = try { Reflekt.constructor<plain.Subject, (Int) -> plain.Subject>()(8).n.toString() }
    catch (_: UnsupportedOperationException) { "unavailable" }
KOTLIN
        cat > "$src/MemberProbe.kt" <<'KOTLIN'
package query
import kotlin.reflect.full.memberFunctions
fun memberProbe() = api.KotlinLeaf::class.memberFunctions.map { it.name }.sorted()
KOTLIN
        cat > "$src/Query.kt" <<'KOTLIN'
package query
fun main() {
    check(runCatching { Class.forName("kotlin.reflect.jvm.internal.KClassImpl") }.isFailure)
    println("state " + createProbe() + "/" + factoryProbe() + "/" + memberProbe())
}
KOTLIN
        probes() {
            run "$@"
            shasum -a 256 "$folder/construction/build/classes/kotlin/main/query/"{Create,Factory,Member}ProbeKt*.class \
                | LC_ALL=C sort > "$folder/$1.sha"
        }
        same_probes() {
            diff -u "$folder/$1.txt" "$folder/$2.txt"
            diff -u "$folder/$1.sha" "$folder/$2.sha"
        }
        unresolved
        probes recovery :construction:clean
        grep -Fxq 'state unavailable/unavailable/[equals, hashCode, toString]' "$folder/recovery.txt"
        specialized 1
        probes recovery-enabled
        assert_incremental Hidden CreateProbe foreign/Subject FactoryProbe KotlinLeaf MemberProbe
        probes recovery-clean :construction:clean
        grep -Fxq 'state 7/8/[added, equals, hashCode, toString]' "$folder/recovery-clean.txt"
        same_probes recovery-clean recovery-enabled
        specialized 2
        probes recovery-body
        assert_incremental foreign/Subject
        grep -Fxq '> Task :foreign:compileJava' "$folder/recovery-body.log"
        same_probes recovery-clean recovery-body
        unresolved
        probes recovery-restored
        assert_incremental Hidden CreateProbe foreign/Subject FactoryProbe KotlinLeaf MemberProbe
        same_probes recovery recovery-restored
        ;;&
    friends|all)
        # KGP associates test with main outside the normal dependency configuration.
        # Without the plugin on main, only the constructor ABI can invalidate this call.
        echo 'include("friends")' >> "$folder/settings.gradle.kts"
        friends=$folder/friends
        mkdir -p "$friends/src/main/kotlin" "$friends/src/test/kotlin"
        cat > "$friends/build.gradle.kts" <<'GRADLE'
plugins {
    kotlin("jvm")
    id("io.heapy.reflekt")
}
val plain = providers.gradleProperty("producer").orNull == "plain"
if (plain) {
    configurations.named("kotlinCompilerPluginClasspathMain") { exclude(group = "io.heapy.reflekt") }
    tasks.named("jar") { enabled = false }
}
tasks.named<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>("compileKotlin") {
    val indexed = !plain
    doFirst { check(pluginClasspath.files.any { it.name.startsWith("reflekt-compiler-") } == indexed) }
}
tasks.named<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>("compileTestKotlin") {
    doFirst {
        val markers = libraries.asFileTree.matching { include("io/heapy/reflekt/generated/constructors/*.class") }
        val names = markers.files.map { it.name }
        check(names.size == names.distinct().size) { "Duplicate private-constructor markers: $names" }
    }
}
tasks.register<JavaExec>("runQuery") {
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("query.QueryKt")
}
GRADLE
        echo 'package query; class Untouched' > "$friends/src/test/kotlin/Untouched.kt"
        cat > "$friends/src/test/kotlin/Query.kt" <<'KOTLIN'
package query
import api.Hidden
import kotlin.reflect.full.createInstance
fun main() {
    val result = try { Hidden::class.createInstance().n.toString() } catch (_: IllegalArgumentException) { "ambiguous" }
    println("state " + result + " calls=" + Hidden.calls)
}
KOTLIN
        friend_model() {
            cat > "$friends/src/main/kotlin/Hidden.kt" <<KOTLIN
package api
internal class Hidden(val n: Int = 7) {
    companion object { var calls = 0 }
    init { calls++ }
    private constructor(s: String $1) : this(s.length + $2)
}
KOTLIN
        }
        friend_run() {
            local tag=friends-$producer-$1 expected=$2
            shift 2
            build "$tag" -Pproducer="$producer" "$@" :friends:runQuery
            grep '^state ' "$folder/$tag.log" | tee "$folder/$tag.txt"
            printf 'state %s\n' "$expected" | diff -u - "$folder/$tag.txt"
            javap -p -c "$friends/build/classes/kotlin/test/query/QueryKt.class" > "$folder/$tag.bytecode"
        }
        for producer in indexed plain; do
            friend_model '' 1
            friend_run base '7 calls=1' :friends:clean
            friend_model '' 2
            friend_run body '7 calls=1'
            assert_incremental friends/Hidden
            friend_model '= ""' 2
            friend_run edit 'ambiguous calls=0'
            assert_incremental friends/Hidden friends/test/Query
            friend_model '= "changed"' 3
            friend_run default-body 'ambiguous calls=0'
            assert_incremental friends/Hidden
            friend_run clean 'ambiguous calls=0' :friends:clean
            diff -u "$folder/friends-$producer-"{clean,edit}.bytecode
            friend_model '' 1
            friend_run restored '7 calls=1'
            assert_incremental friends/Hidden friends/test/Query
            diff -u "$folder/friends-$producer-"{base,restored}.bytecode
        done
        ;;&
    direct|all)
        # A compiler-only JAR added by the build author is absent from compileClasspath.
        echo 'include("vendor", "direct")' >> "$folder/settings.gradle.kts"
        direct=$folder/direct
        vendor=$folder/vendor
        mkdir -p "$direct/src/main/kotlin" "$vendor/src/main/kotlin"
        echo 'plugins { kotlin("jvm") }' > "$vendor/build.gradle.kts"
        cat > "$direct/build.gradle.kts" <<'GRADLE'
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

plugins {
    kotlin("jvm")
    id("io.heapy.reflekt")
    application
}
val library = files("plain.jar")
tasks.named<KotlinCompile>("compileKotlin") { libraries.from(library) }
dependencies { runtimeOnly(library) }
application { mainClass = "query.QueryKt" }
GRADLE
        cat > "$direct/src/main/kotlin/Query.kt" <<'KOTLIN'
package query
import kotlin.reflect.full.createInstance
import vendor.Plain
fun main() {
    check(runCatching { Class.forName("kotlin.reflect.jvm.internal.KClassImpl") }.isFailure)
    val result = try { Plain::class.createInstance().n.toString() }
        catch (_: IllegalArgumentException) { "ambiguous" }
    println("state " + result + " calls=" + Plain.calls)
}
KOTLIN
        echo 'package unrelated; class Sentinel' > "$direct/src/main/kotlin/Sentinel.kt"
        replace_library() {
            cat > "$vendor/src/main/kotlin/Plain.kt" <<KOTLIN
package vendor
class Plain(val n: Int = 9) {
    companion object { var calls = 0 }
    init { calls++ }
    private constructor(s: String $1) : this($2)
}
KOTLIN
            build vendor-"$3" :vendor:jar
            cp "$vendor/build/libs/vendor.jar" "$direct/plain.jar"
        }
        run_direct() {
            local tag=$1
            shift
            build direct-"$tag" --configuration-cache "$@" :direct:run
            grep '^state ' "$folder/direct-$tag.log" | tee "$folder/direct-$tag.txt"
            javap -p -c "$direct/build/classes/kotlin/main/query/QueryKt"*.class > "$folder/direct-$tag.bytecode"
        }
        replace_library '' 1 initial
        run_direct initial
        grep -Fxq 'state 9 calls=1' "$folder/direct-initial.txt"
        replace_library '= "default"' 2 edited
        run_direct edited
        run_direct rebuilt :direct:clean
        grep -Fq 'Configuration cache entry reused.' "$folder/direct-edited.log"
        grep -Fxq 'state ambiguous calls=0' "$folder/direct-rebuilt.txt"
        diff -u "$folder/direct-"{rebuilt,edited}.txt
        diff -u "$folder/direct-"{rebuilt,edited}.bytecode
        replace_library '= "changed"' 3 body
        run_direct body
        grep -Fq ':direct:compileKotlin UP-TO-DATE' "$folder/direct-body.log"
        diff -u "$folder/direct-"{rebuilt,body}.txt
        replace_library '' 4 restored
        run_direct restored
        diff -u "$folder/direct-"{initial,restored}.txt
        diff -u "$folder/direct-"{initial,restored}.bytecode
        ;;
esac
