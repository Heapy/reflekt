#!/usr/bin/env bash
# Only generated calls name the helpers whose signatures change.
set -euo pipefail
cd "$(dirname "$0")/.."
source integration/consumer-evidence.sh
version=${1:-2.5.0}
[[ "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || exit 2
folder=build/adapter-history-$version
app=$folder/app/src/main/kotlin
lib=$folder/library/src/main/kotlin
adapter_project "$folder"
echo 'plugins { kotlin("jvm") }' > "$folder/library/build.gradle.kts"
cat > "$folder/app/build.gradle.kts" <<'GRADLE'
plugins {
    kotlin("jvm")
    id("io.heapy.reflekt")
    application
}
configurations.configureEach { exclude(group = "io.heapy.reflekt", module = "reflekt-runtime") }
// Compile against editable provider contracts. Load the published core first at run time.
val core = "io.heapy.reflekt:reflekt-core:2.0.0-SNAPSHOT"
val original = configurations.detachedConfiguration(dependencies.create(core)).apply { isTransitive = false }
val partialCore = tasks.register<Jar>("partialCore") {
    archiveClassifier.set("partial-core")
    from(original.elements.map { zipTree(it.single().asFile) })
    exclude("io/heapy/reflekt/index/IndexSink.class", "io/heapy/reflekt/metadata/MetadataBuilder.class")
    exclude("io/heapy/reflekt/invocation/ArgumentBinderKt.class", "io/heapy/reflekt/invocation/PairInvoker.class")
    exclude("io/heapy/reflekt/invocation/TripleInvoker.class", "io/heapy/reflekt/invocation/ConversionErrorsKt.class")
}
dependencies {
    runtimeOnly(files(original))
    implementation(project(":library"))
    compileOnly(files(partialCore))
}
application { mainClass = "query.MainKt" }
GRADLE
cat > "$lib/Storage.kt" <<'KOTLIN'
package external
interface Storage<T>
enum class Gate { READY }
annotation class Mark(val gate: Gate)
KOTLIN
cat > "$app/Values.kt" <<'KOTLIN'
package query
interface Values : external.Storage<UInt>
KOTLIN
cat > "$app/Label.kt" <<'KOTLIN'
package query
@external.Mark(external.Gate.READY) fun label() = "ready"
KOTLIN
for name in First Second; do
    cat > "$app/$name.kt" <<KOTLIN
package query
import kotlin.reflect.KCallable
import kotlin.reflect.full.contextParameters
@OptIn(ExperimentalContextParameters::class)
fun read$name(callable: KCallable<*>) = callable.contextParameters
class $name { fun advance(value: Int) = value + 1 }
KOTLIN
done
cat > "$app/Flag.kt" <<'KOTLIN'
package query
import kotlin.reflect.KClass
fun finalFlag(type: KClass<*>) = type.isFinal
fun join(first: String, second: String, third: Boolean) = first + second + third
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
class Parcel(first: String, second: String, third: String)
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
numbers() {
    cat > "$lib/Numbers.kt" <<KOTLIN
package io.heapy.reflekt.invocation
fun isOmitted(value: Any?): Boolean = false
fun intArgument(value: Any?): $1 = $2
KOTLIN
}
primitive() {
    cat > "$lib/Primitive.kt" <<KOTLIN
package io.heapy.reflekt.invocation
fun rejectPrimitive(value: $1): Nothing = throw IllegalArgumentException()
KOTLIN
}
construction() {
    cat > "$lib/Construction.kt" <<KOTLIN
package io.heapy.reflekt.invocation
fun constructionFailure(failure: Throwable): $1 = failure
KOTLIN
}
pair() {
    cat > "$lib/Pair.kt" <<KOTLIN
package io.heapy.reflekt.invocation
fun interface PairInvoker : (Array<out Any?>) -> Any? {
    fun $1(first: Any?, second: Any?): Any?
    override fun invoke(args: Array<out Any?>) = $1(args[0], args[1])
}
KOTLIN
}
triple() {
    cat > "$lib/Triple.kt" <<KOTLIN
package io.heapy.reflekt.invocation
fun interface TripleInvoker : (Array<out Any?>) -> Any? {
    fun invokeTriple(first: Any?, second: Any?, third: $1): Any?
    override fun invoke(args: Array<out Any?>) = invokeTriple(args[0], args[1], args[2] as $1)
}
KOTLIN
}
sink() {
    sed -e '/^class Probe/d' -e "s/constructors: ((String)/constructors: (($1)/" \
        integration/incompatible-runtime/index/Sink.kt > "$lib/Sink.kt"
}
builder() {
    sed -e '/^class Probe/d' -e '/^import io.heapy.reflekt.invocation.Arguments$/d' \
        -e 's/(Arguments)/(Array<out Any?>)/g' -e "s/plainParameter(name: String?)/plainParameter(name: String?$1)/" \
        -e "s/zero: () -> Any/zero: () -> ${2:-Any}/" \
        -e "s/grouped: Boolean/grouped: ${3:-Boolean}/" \
        integration/incompatible-runtime/metadata/Builder.kt > "$lib/Builder.kt"
}
valid() {
    local tag=$1
    shift
    adapter 'receiver: KCallable<*>' KParameter
    flags ', flag: Int'
    pair invokePair
    triple 'Any?'
    sink MetadataBuilder
    builder ', flags: Int'
    numbers Int 'value as Int'
    primitive 'Any?'
    construction Throwable
    build "$@" :app:run > "$folder/$tag.log" 2>&1 || { tail -40 "$folder/$tag.log"; exit 1; }
    grep -Fxq 'Both adapters linked' "$folder/$tag.log"
    local classes=$folder/app/build/classes/kotlin/main/query
    local helpers=$classes/../io/heapy/reflekt/runtime
    javap -p -c "$classes/"{First,Second,Flag,Main}Kt.class "$classes/"ReflektIndex_*.class \
        "$helpers/ExplicitKt.class" "$helpers/"ReflektIndex_*.class > "$folder/$tag.bytecode"
    [[ $(grep -c 'NumbersKt.intArgument:' "$folder/$tag.bytecode") -eq 2 ]]
    [[ $(grep -c 'InvokeDynamic .*:invokePair:' "$folder/$tag.bytecode") -eq 2 ]]
    [[ $(grep -c 'InvokeDynamic .*:invokeTriple:' "$folder/$tag.bytecode") -eq 1 ]]
    [[ $(grep -c 'IndexSink.addType:' "$folder/$tag.bytecode") -eq 5 ]]
    [[ $(grep -c 'MetadataBuilder.valueArgument:' "$folder/$tag.bytecode") -eq 1 ]]
    [[ $(grep -c 'MetadataBuilder.deferredAnnotations:' "$folder/$tag.bytecode") -eq 1 ]]
    [[ $(grep -c 'MetadataBuilder.plainParameter:' "$folder/$tag.bytecode") -eq 6 ]]
    grep -q 'PrimitiveKt.rejectPrimitive:' "$folder/$tag.bytecode"
    grep -q 'ConstructionKt.constructionFailure:' "$folder/$tag.bytecode"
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
numbers Boolean false
verify_broken_link "$folder" "$version" number "Incompatible helper intArgument" library/Numbers app/First app/Second
valid number-restored
diff -u "$folder/baseline.bytecode" "$folder/number-restored.bytecode"
pair changed
verify_broken_link "$folder" "$version" pair "Incompatible interface PairInvoker" library/Pair app/First app/Second
valid pair-restored
diff -u "$folder/baseline.bytecode" "$folder/pair-restored.bytecode"
triple String
verify_broken_link "$folder" "$version" triple "Incompatible interface TripleInvoker" library/Triple app/Flag
valid triple-restored
diff -u "$folder/baseline.bytecode" "$folder/triple-restored.bytecode"
primitive Any
verify_broken_link "$folder" "$version" primitive "Incompatible helper rejectPrimitive" library/Primitive app/Flag
valid primitive-restored
diff -u "$folder/baseline.bytecode" "$folder/primitive-restored.bytecode"
construction Any
verify_broken_link "$folder" "$version" construction "Incompatible helper constructionFailure" library/Construction app/Main
valid construction-restored
diff -u "$folder/baseline.bytecode" "$folder/construction-restored.bytecode"
sink String
verify_broken_link "$folder" "$version" sink "Incompatible method IndexSink[.]addType" library/Sink app/First app/Second app/Main app/Values
valid sink-restored
diff -u "$folder/baseline.bytecode" "$folder/sink-restored.bytecode"
builder ''
verify_broken_link "$folder" "$version" builder "Incompatible method MetadataBuilder[.]plainParameter" \
    library/Builder app/First app/Second app/Flag app/Explicit
valid builder-restored
diff -u "$folder/baseline.bytecode" "$folder/builder-restored.bytecode"
builder ', flags: Int' 'Any?'
verify_broken_link "$folder" "$version" value "Incompatible method MetadataBuilder[.]valueArgument" library/Builder app/Values
valid value-restored
diff -u "$folder/baseline.bytecode" "$folder/value-restored.bytecode"
builder ', flags: Int' Any Int
verify_broken_link "$folder" "$version" annotation "Incompatible method MetadataBuilder[.]deferredAnnotations" library/Builder app/Label
valid annotation-restored
diff -u "$folder/baseline.bytecode" "$folder/annotation-restored.bytecode"
