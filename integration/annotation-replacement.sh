#!/usr/bin/env bash
# Swap annotation defaults underneath a frozen client, then swap only a nested dependency.
set -euo pipefail
cd "$(dirname "$0")/.."
version=${1:-2.5.0}
folder=build/annotation-replacement-$version
python3 integration/sync_consumer.py "$folder"
echo 'include("ordinary")' >> "$folder/settings.gradle.kts"
mkdir -p "$folder/ordinary/src/main/kotlin" "$folder/library" "$folder/client"
echo 'plugins { kotlin("jvm") }' > "$folder/ordinary/build.gradle.kts"
cat >> "$folder/lib/build.gradle.kts" <<'GRADLE'
dependencies { implementation(project(":ordinary")) }
kotlin.sourceSets.main { kotlin.setSrcDirs(listOf("../library")) }
reflekt {
    indexIncludes.set(setOf("intermediate.Ann", "intermediate.Many", "intermediate.Tag",
        "intermediate.Marker", "intermediate.Shift", "intermediate.MethodMark", "intermediate.InputMark",
        "intermediate.Replaced"))
}
GRADLE
for lane in oracle probe; do
    mkdir -p "$folder/$lane/interop"
    cp "$folder/$lane/src/main/kotlin/JavaHandle.kt" "$folder/$lane/interop/"
    cat >> "$folder/$lane/build.gradle.kts" <<'GRADLE'
kotlin.sourceSets.main { kotlin.setSrcDirs(listOf("../client", "interop")) }
application { mainClass = "frozen.ClientKt" }
dependencies {
    implementation(project(":ordinary"))
    if (providers.gradleProperty("frozen").isPresent) implementation(files("../original.jar"))
    else implementation(project(":lib"))
}
GRADLE
done
cat >> "$folder/probe/build.gradle.kts" <<'GRADLE'
reflekt {
    mode.set(io.heapy.reflekt.ReflectionMode.STRICT)
    indexIncludes.set(setOf("frozen.Model", "frozen.IndexedShift", "frozen.Timed", "frozen.Envelope", "frozen.ClientRead"))
}
val adapter by configurations.creating { isTransitive = false }
dependencies { adapter("io.heapy.reflekt:reflekt-fallback:2.0.0-SNAPSHOT") }
tasks.register<Sync>("adapterJar") {
    from(adapter)
    into(layout.buildDirectory.dir("optional"))
}
GRADLE
build() {
    local tag=$1
    shift
    ./gradlew -p "$folder" -Pcompiler="$version" --no-build-cache --console=plain "$@" > "$folder/$tag.log" 2>&1 ||
        { tail -60 "$folder/$tag.log"; exit 1; }
}
ordinary() {
    cat > "$folder/ordinary/src/main/kotlin/Plain.kt" <<KOTLIN
package plain
$1 class Secret { companion object { init { error("class initialized") } } }
annotation class Plain(val type: kotlin.reflect.KClass<*> = Secret::class)

// An untransformed library receives the frozen client's resolved handle.
fun read(target: kotlin.reflect.KCallable<*>, instance: Any) = target.call(instance)
fun only(target: kotlin.reflect.KCallable<*>) = target.annotations.single()

fun invoke(target: kotlin.reflect.KCallable<*>, instance: Any): kotlin.reflect.KParameter {
    val (owner, input) = target.parameters
    check(target.callBy(mapOf(owner to instance, input to "echo")) == "echo")
    return input
}
KOTLIN
}
ordinary private
cp "$folder/annotation-replacement/Client.kt" "$folder/client/"
oracle="$folder/oracle/build/install/oracle/lib"
probe="$folder/probe/build/install/probe/lib"
run_clients() {
    local tag=$1
    if compgen -G "$probe/kotlin-reflect-*.jar" || compgen -G "$probe/reflekt-fallback-*.jar"; then exit 1; fi
    local full=("$oracle"/kotlin-reflect-*.jar)
    java -cp "$oracle/*" frozen.ClientKt > "$folder/$tag-oracle.txt"
    java -cp "$probe/*:$folder/probe/build/optional/*:${full[0]}" frozen.ClientKt > "$folder/$tag-adapter.txt"
    java -cp "$probe/*" frozen.ClientKt > "$folder/$tag-minimal.txt"
    diff -u "$folder/$tag-oracle.txt" "$folder/$tag-adapter.txt"
    if [[ $tag != opaque ]]; then
        diff -u "$folder/$tag-oracle.txt" "$folder/$tag-minimal.txt"
    fi
}
run_parameters() {
    local tag=$1 expected=$2 lane parameter
    local full=("$oracle"/kotlin-reflect-*.jar)
    java -cp "$oracle/*" frozen.ParameterClient > "$folder/$tag-parameter-oracle.txt"
    java -cp "$probe/*:$folder/probe/build/optional/*:${full[0]}" frozen.ParameterClient > "$folder/$tag-parameter-adapter.txt"
    java -cp "$probe/*:${full[0]}" frozen.ParameterClient > "$folder/$tag-parameter-full.txt"
    java -cp "$probe/*" frozen.ParameterClient > "$folder/$tag-parameter-minimal.txt"
    for lane in oracle adapter full minimal; do
        parameter=$expected
        if [[ $tag == removed && $lane == oracle && $version == 2.4.21 ]]; then
            parameter='!InvocationTargetException/IncompleteAnnotationException'
        fi
        printf 'parameter=%s\n' "$parameter" | diff -u - "$folder/$tag-parameter-$lane.txt"
    done
}
for phase in initial added opaque removed; do
    case $phase in
        initial|added) scalar=' = Plain(String::class)' array=' = [Plain(String::class)]' expected=java.lang.String ;;
        opaque) scalar=' = Plain()' array=' = [Plain()]' expected=plain.Secret ;;
        removed) scalar='' array='' expected='!IncompleteAnnotationException' ;;
    esac
    # The current library reads the new element. The frozen client never calls the retired getter.
    fields='val label: String = "source", val retired: Int = 17, val keep: Int = 7'
    readField=retired
    case $phase in
        added|removed)
            default=' = 23'
            if [[ $phase == removed ]]; then default=''; fi
            fields="val keep: Int = 8, val replacement: Int$default, val label: String = \"updated\""
            readField=replacement ;;
    esac
    element='' marker='' extra='' methodMark='' inputMark='' timing=0/0/0
    replaced='' order='[explicit]'
    markerValue='fun value(tag: Marker) = 0'
    reader='fun readB(tag: Tag) = 0'
    if [[ $phase == added ]]; then
        # A generated entry point must survive changes to the first declaration in the file.
        extra='internal class First'
        element=', val b: Int = 2'
        # A marker can gain a default without recompiling the method or its local envelope.
        methodMark='(val signal: MethodSignal = MethodSignal.READY)'
        inputMark='(val signal: InputSignal = InputSignal.READY)'
        replaced=', val hidden: HiddenSignal = HiddenSignal.READY'
        order='[hidden, explicit]'
        case "$version" in
            2.4.21) timing=0/2/2 ;;
            2.5.0) timing=0/1/2 ;;
            *) exit 1 ;;
        esac
        marker='(val codes: IntArray = [2, 3])'
        markerValue='fun value(tag: Marker): Int { tag.codes[0] = 9; return tag.codes.first() }'
        reader='fun readB(tag: Tag) = tag.b'
    fi
    cat > "$folder/library/Annotation.kt" <<KOTLIN
package intermediate
import plain.Plain
$extra
object Timing { var loads = 0 }
object DefaultSequence { val events = mutableListOf<String>() }
enum class DirectSignal { READY; init { DefaultSequence.events += "explicit" } }
enum class HiddenSignal { READY; init { DefaultSequence.events += "hidden" } }
annotation class Replaced(val direct: DirectSignal$replaced)
enum class MethodSignal { READY; init { Timing.loads++ } }
enum class InputSignal { READY; init { Timing.loads++ } }
annotation class MethodMark$methodMark
annotation class InputMark$inputMark
annotation class Marker$marker
$markerValue
annotation class Tag(val a: Int = 1$element)
annotation class Shift($fields)
fun readShift(tag: Shift) = listOf(tag.label, tag.$readField, tag.keep).joinToString("/")
$reader
fun inspect(tag: Tag): String {
    val peer = Tag(a = tag.a)
    return listOf(tag.a, readB(tag), tag == peer, peer == tag, tag.hashCode(),
        tag.hashCode() == peer.hashCode(), tag.toString()).joinToString("/")
}
annotation class Ann(val box: Plain$scalar)
annotation class Many(val name: String, val boxes: Array<Plain>$array, val control: Int = 7)
private class Own
annotation class Both(val own: kotlin.reflect.KClass<*> = Own::class, val box: Plain = Plain())
KOTLIN
    if [[ $phase == initial ]]; then
        build "$phase" :probe:installDist :oracle:installDist :probe:adapterJar
        cp "$probe/lib.jar" "$folder/original.jar"
        cp "$probe/probe.jar" "$folder/probe.jar"
    else
        build "$phase" :lib:jar
        for lane in "$oracle" "$probe"; do cp "$folder/lib/build/libs/lib.jar" "$lane/lib.jar"; done
    fi
    cmp "$probe/probe.jar" "$folder/probe.jar"
    run_clients "$phase"
    for path in indexed literal; do
        grep -Fxq "$path=$expected/$expected/key/7" "$folder/$phase-oracle.txt"
        if [[ $phase == opaque ]]; then
            grep -Fxq "$path=!UnsupportedOperationException" "$folder/$phase-minimal.txt"
        fi
    done
    grep -Fxq 'explicit=int/int/key/7' "$folder/$phase-oracle.txt"
    grep -Fxq 'explicit=int/int/key/7' "$folder/$phase-minimal.txt"
    case $phase in
        added) indexed=known/23/11 literal=updated/23/8 explicit=known/23/13 ;;
        removed) indexed='!IncompleteAnnotationException' literal=$indexed explicit=$indexed ;;
        *) indexed=known/17/11 literal=source/17/7 explicit=known/41/13 ;;
    esac
    run_parameters "$phase" "$indexed"
    for lane in oracle adapter minimal; do
        grep -Fxq "added-defaults=$timing" "$folder/$phase-$lane.txt"
        grep -Fxq "added-order=$order" "$folder/$phase-$lane.txt"
        printf 'shift-indexed=%s\nshift-literal=%s\nshift-explicit=%s\n' "$indexed" "$literal" "$explicit" |
            diff -u - <(grep '^shift-' "$folder/$phase-$lane.txt")
    done
    if [[ $phase == added ]]; then
        grep -Fxq 'marker=2' "$folder/$phase-oracle.txt"
        grep -Eq '^tag-indexed=1/2/true/true/-?[0-9]+/true/@intermediate.Tag' "$folder/$phase-oracle.txt"
        grep -Eq '^tag-literal=1/2/true/true/-?[0-9]+/true/@intermediate.Tag' "$folder/$phase-oracle.txt"
        grep -Eq '^tag-explicit=9/2/true/true/-?[0-9]+/true/@intermediate.Tag' "$folder/$phase-oracle.txt"
    fi
done

# A restricted sibling in Both requires a reader for own. Its holder must never be
# assumed to contain read_box when Plain's default becomes accessible in a new JAR.
ordinary public
cat > "$folder/client/Client.kt" <<'KOTLIN'
package frozen
import intermediate.Both
@Both class Model
fun main() {
    val annotation = Model::class.annotations.single() as Both
    println(annotation.own.java.name + "/" + annotation.box.type.java.name)
}
KOTLIN
build holder -Pfrozen :probe:installDist :oracle:installDist
cmp "$folder/original.jar" "$probe/original.jar"
run_clients holder
grep -Fxq 'intermediate.Own/plain.Secret' "$folder/holder-oracle.txt"
echo "Verified added annotation elements, reordered keys, live and removed defaults and independent readers on $version"
