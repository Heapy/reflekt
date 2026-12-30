#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
version=${1:-2.5.0}
[[ "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || exit 2
folder=build/abi-$version
python3 integration/sync_consumer.py "$folder"
lib=$folder/lib/src/main/kotlin/Dependency.kt
app=$folder/app/src/main/kotlin/Frozen.kt
# Their compiled closures share erased classifiers, but the order of the foreign edges is stable.
cat > "$folder/foreign/src/main/kotlin/Order.kt" <<'KOTLIN'
package foreign
interface Note
interface Read : Collection<Int>, Note
interface Write : Note, MutableCollection<Int>
KOTLIN
cat > "$app" <<'KOTLIN'
package frozen

import io.heapy.reflekt.Reflekt
import kotlin.reflect.KClass
import kotlin.reflect.KType
import kotlin.reflect.full.allSuperclasses
import kotlin.reflect.full.allSupertypes
import kotlin.reflect.full.isSubtypeOf
import kotlin.reflect.typeOf
import kotlin.reflect.full.isSubclassOf
import kotlin.reflect.full.isSuperclassOf
import kotlin.reflect.full.memberProperties
import shared.*

class Child : Parent()
internal class HiddenChild : Parent()
internal class HiddenGeneric<T> : Parent()
class PublicAcross : Swapped(), wide.Loose
internal class HiddenAcross : Swapped(), wide.Loose
class DiamondChild : Branch<String>()
class SplitChild : ChangingParent(), ChosenSide
@JvmInline value class Ticket(val number: Int) { init { require(number > 0) } }
class TicketStore : Storage<Ticket>()
@JvmInline value class Envelope(val ticket: Ticket)
class Envelopes : Storage<Envelope?>()
interface IndexedRead : FormerRead, FormerWrite, foreign.Read
internal interface LiteralRead : FormerRead, FormerWrite, foreign.Read
internal interface LiteralWrite : FormerRead, FormerWrite, foreign.Write
interface DirectMissing : FormerRead, Wire<Selected>
internal interface HiddenMissing : FormerRead, Wire<Selected>

private fun projections(types: Collection<KType>) = types.map {
    when (it) {
        typeOf<MutableCollection<Int>>() -> "MutableCollection"
        typeOf<Collection<Int>>() -> "Collection"
        else -> (it.classifier as KClass<*>).simpleName
    }
}

class Routes {
    @First fun route() = Unit
    @Second fun route(value: Int) = value
    @Second val enabled = true
}

private fun routes(): List<Boolean> {
    val methods = Reflekt.methods().declaredIn(Routes::class).withMetaAnnotation<Enabled>()
    return listOf(
        methods.withParameters().toList().isNotEmpty(),
        methods.withParameters(typeOf<Int>()).toList().isNotEmpty(),
        Reflekt.properties().declaredIn(Routes::class).withMetaAnnotation<Enabled>().toList().isNotEmpty(),
    )
}

private fun diamond(type: KClass<*>) = type.allSupertypes.let { parents ->
    val argument = parents.single { it.classifier == DiamondRoot::class }.arguments.single().type!!
    val nested = argument.arguments.single().type!!
    listOf(parents.size, type.allSuperclasses.map { it.simpleName }.sortedBy { it },
        (argument.classifier as KClass<*>).simpleName, nested.classifier == String::class, nested.isMarkedNullable,
        typeOf<DiamondChild>().isSubtypeOf(typeOf<DiamondRoot<List<String?>>>()),
        typeOf<DiamondChild>().isSubtypeOf(typeOf<DiamondRoot<Set<String?>>>()),
        typeOf<DiamondChild>().isSubtypeOf(typeOf<Knot<Branch<String>>>()))
}

private fun transitive(child: KClass<*>) = listOf(
    child.allSuperclasses.map { it.simpleName }.sortedBy { it },
    child.allSupertypes.map { (it.classifier as KClass<*>).simpleName }.sortedBy { it },
    child.allSupertypes.first { it.classifier == Trait::class }.arguments.single().type?.classifier == String::class,
)

// The original dependency has no method that consumes T. Only the child knows its wrapper.
private fun ticketStorage(): String {
    val put = TicketStore::class.members.singleOrNull { it.name == "put" } ?: return "absent"
    val store = TicketStore()
    val (receiver, _, value) = put.parameters
    fun insert(item: Any?) = put.callBy(mapOf(receiver to store, value to item))
    val wrong = runCatching { insert(1) }.exceptionOrNull()
    check(wrong is IllegalArgumentException && wrong.cause == null && store.last() == null)
    check((insert(null) as Ticket).number == 0 && store.last()!!.number == 0)
    check(put.call(store, 2, Ticket(7)) == Ticket(7))
    val envelopes = Envelopes()
    val send = Envelopes::class.members.single { it.name == "put" }
    val invalid = runCatching { send.call(envelopes, 1, Ticket(8)) }.exceptionOrNull()
    check(invalid is IllegalArgumentException && invalid.cause == null && envelopes.last() == null)
    val valid = Envelope(Ticket(8))
    check(send.call(envelopes, 1, valid) == valid && envelopes.last() == valid)
    check(send.call(envelopes, 1, null) == null && envelopes.last() == null)
    return store.last()!!.number.toString()
}

fun main(args: Array<String>) {
    if (args.singleOrNull() == "split") {
        val roots = SplitChild::class.allSupertypes.filter { it.classifier == Trait::class }
        println(listOf(roots.map { (it.arguments.single().type!!.classifier as KClass<*>).simpleName }.sortedBy { it },
            SplitChild::class.allSuperclasses.count { it == Trait::class },
            typeOf<SplitChild>().isSubtypeOf(typeOf<Trait<Int>>()),
            typeOf<SplitChild>().isSubtypeOf(typeOf<Trait<String>>()),
            typeOf<SplitChild>().isSubtypeOf(typeOf<Trait<Long>>())))
        return
    }
    if (args.singleOrNull() == "missing") {
        fun unavailable(query: () -> Any) {
            val failure = runCatching(query).exceptionOrNull()
            check(failure is NoClassDefFoundError && failure.cause is ClassNotFoundException)
        }
        unavailable { DirectMissing::class.allSupertypes }
        unavailable { HiddenMissing::class.allSuperclasses }
        println("missing argument")
        return
    }
    if (args.singleOrNull() == "branch") {
        println(projections(LiteralRead::class.allSupertypes))
        return
    }
    check(Reflekt.methods().declaredIn(Dense::class).withMetaAnnotation<wide.Route>().toList().size == 48)
    val dense = Reflekt.methods().declaredIn(DenseParameters::class).toList()
    check(dense.size == 48)
    check(io.heapy.reflekt.runtime.indexedValueParameters(dense.first()).map { it.annotations.size } == listOf(96, 96))
    val read = projections(LiteralRead::class.allSupertypes)
    check(read == projections(IndexedRead::class.allSupertypes))
    check(LiteralWrite::class.allSuperclasses.toList() == LiteralWrite::class.allSupertypes.map { it.classifier })
    println("read=$read")
    println("write=" + projections(LiteralWrite::class.allSupertypes))
    println("diamond=" + diamond(DiamondChild::class))
    println("transitive=" + transitive(Child::class))
    println("storage=" + ticketStorage())
    check(HiddenGeneric::class.allSuperclasses.toSet() == Child::class.allSuperclasses.toSet())
    check(Dependency::class.members.single { it.name == "first" }.name == "first")
    val replaced = PublicAcross::class.allSuperclasses.map { it.simpleName }.sortedBy { it }
    check(HiddenAcross::class.allSuperclasses.map { it.simpleName }.sortedBy { it } == replaced)
    check(HiddenAcross::class.allSupertypes.map { (it.classifier as KClass<*>).simpleName }.sortedBy { it } == replaced)
    println("replaced=$replaced")
    println("hidden=" + listOf(
        HiddenChild::class.allSuperclasses.map { it.simpleName }.sortedBy { it },
        HiddenChild::class.allSupertypes.map { (it.classifier as KClass<*>).simpleName }.sortedBy { it },
        HiddenChild::class.allSupertypes.first { it.classifier == Trait::class }.arguments.single().type?.classifier == String::class,
    ))
    println("literal=" + listOf(
        Child::class.allSuperclasses.map { it.simpleName }.sortedBy { it },
        Child::class.allSupertypes.map { (it.classifier as KClass<*>).simpleName }.sortedBy { it },
        typeOf<Child>().isSubtypeOf(typeOf<Trait<String>>()),
    ))
    println("fields=" + Dependency::class.memberProperties.map { it.name }.sorted())
    println("children=" + Reflekt.subtypesOf(Marker::class).map { it.simpleName!! }.sorted())
    println("classes=" + Reflekt.classes().withSuperType<Marker>().toList().map { it.kClass.simpleName!! }.sorted())
    println("relations=" + listOf(Child::class.isSubclassOf(Marker::class),
        Parent::class.isSubclassOf(Marker::class), Marker::class.isSuperclassOf(Child::class)))
    println("modifiers=" + listOf(Dependency::class.isFinal, Dependency::class.isOpen))
    println("singleton=" + (Candidate::class.objectInstance != null))
    println("routes=" + routes())
    val factory = runCatching { Reflekt.constructor<Dependency, (Int) -> Dependency>() }
    println("factory=" + factory.fold({ it(7).first }, { it.javaClass.simpleName }))
}
KOTLIN
# One old fixed-size batch of 48 members with 96 markers each exceeded the JVM's 64 KiB method limit.
python3 - "$folder" "$app" <<'PYTHON'
from pathlib import Path
import sys

declarations = Path(sys.argv[1]) / "foreign/src/main/kotlin/Markers.kt"
markers = [f"Marker{i}" for i in range(96)]
declarations.write_text("package wide\ninterface Stable\ninterface Loose : Stable\nannotation class Route\n" +
                        "".join(f"annotation class {name}\n" for name in markers[:-1]) +
                        f"@Route annotation class {markers[-1]}\n")
with Path(sys.argv[2]).open("a") as source:
    names = " ".join(f"@wide.{name}" for name in markers)
    source.write("class Dense {\n")
    for number in range(48):
        source.write(f"    {names} fun item{number}() = {number}\n")
    source.write("}\nclass DenseParameters {\n")
    for number in range(48):
        source.write(f"    fun item{number}({names} a: Int, {names} b: Int) = a + b\n")
    source.write("}\n")
PYTHON
echo 'application { mainClass = "frozen.FrozenKt" }' >> "$folder/app/build.gradle.kts"
build() {
    ./gradlew -p "$folder" -Pcompiler="$version" -Pfallback=false --console=plain "$@" >"$folder/abi.log" 2>&1 ||
        { tail -60 "$folder/abi.log"; exit 1; }
}
cat > "$lib" <<'KOTLIN'
package shared
class Dependency(val first: Int)
interface Marker
interface Trait<T>
interface DiamondRoot<T>
interface DiamondLeft<T> : DiamondRoot<List<T?>>
interface DiamondRight<T> : DiamondRoot<List<T?>>
interface Knot<T : Knot<T>>
open class Branch<T> : DiamondLeft<T>, DiamondRight<T>, Knot<Branch<T>>
interface Side<T> : Trait<T>
typealias ChosenSide = Side<Int>
open class ChangingParent : Trait<Int>
open class Storage<T> { fun last(): T? = null }
open class Parent : Trait<Int>
interface FormerMarker
interface Payload<T>
interface Wire<T> : Payload<List<T>>
typealias Selected = FormerMarker
interface FormerRead : Collection<Int>, FormerMarker
interface FormerWrite : MutableCollection<Int>, FormerMarker
interface BeforeLayer
open class Swapped : BeforeLayer
class Candidate
annotation class Enabled
@Enabled annotation class First
annotation class Second
KOTLIN
python3 integration/metadata_width.py "$folder"
build :app:installDist :width:run
grep -Fx "Large metadata OK" "$folder/abi.log"
javap -p -c "$folder/app/build/classes/kotlin/main/frozen/FrozenKt.class" > "$folder/frozen.bytecode"
grep -q 'linkedSuperclasses:' "$folder/frozen.bytecode"
grep -q 'linkedSupertypes:' "$folder/frozen.bytecode"
grep -q 'indexedSingleMember:' "$folder/frozen.bytecode"
installed="$folder/app/build/install/app"
cp "$installed/lib/lib.jar" "$folder/before.jar"
# The frozen class file keeps the old alias expansion. A changed parent can add another projection.
check_split() {
    "$installed/bin/app" split > "$folder/split.txt"
    diff -u <(printf '%s\n' "$1") "$folder/split.txt"
}
check_split '[[Int], 1, true, false, false]'
"$installed/bin/app" > "$folder/before.txt"
grep -Fx 'read=[FormerRead, Collection, Iterable, Any, FormerMarker, FormerWrite, MutableCollection, Read, Note]' "$folder/before.txt"
grep -Fx 'write=[FormerRead, Collection, Iterable, Any, FormerMarker, FormerWrite, MutableCollection, Write, Note]' "$folder/before.txt"
grep -Fx 'diamond=[6, [Any, Branch, DiamondLeft, DiamondRight, DiamondRoot, Knot], List, true, true, true, false, true]' "$folder/before.txt"
grep -Fx 'transitive=[[Any, Parent, Trait], [Any, Parent, Trait], false]' "$folder/before.txt"
grep -Fx 'hidden=[[Any, Parent, Trait], [Any, Parent, Trait], false]' "$folder/before.txt"
grep -Fx 'replaced=[Any, BeforeLayer, Loose, Stable, Swapped]' "$folder/before.txt"
grep -Fx 'literal=[[Any, Parent, Trait], [Any, Parent, Trait], false]' "$folder/before.txt"
grep -Fx 'classes=[]' "$folder/before.txt"
grep -Fx 'fields=[first]' "$folder/before.txt"
grep -Fx 'children=[]' "$folder/before.txt"
grep -Fx 'relations=[false, false, false]' "$folder/before.txt"
grep -Fx 'modifiers=[true, false]' "$folder/before.txt"
grep -Fx 'singleton=false' "$folder/before.txt"
grep -Fx 'routes=[true, false, false]' "$folder/before.txt"
grep -Fx 'factory=7' "$folder/before.txt"
grep -Fx 'storage=absent' "$folder/before.txt"
cat > "$lib" <<'KOTLIN'
package shared
open class Dependency(val first: Int) {
    constructor(first: Number) : this(first.toInt())
    val extra get() = 0
}
interface Marker
interface Trait<T>
interface DiamondRoot<T>
interface DiamondLeft<T> : DiamondRoot<Set<T?>>
interface DiamondRight<T> : DiamondRoot<Set<T?>>
interface Knot<T : Knot<T>>
open class Branch<T> : DiamondLeft<T>, DiamondRight<T>, Knot<Branch<T>>
interface Side<T> : Trait<T>
typealias ChosenSide = Side<String>
open class ChangingParent : Trait<String>
open class Storage<T> {
    private var item: T? = null
    fun last(): T? = item
    fun put(count: Int = 1, value: T): T {
        check(count > 0)
        item = value
        return value
    }
}
open class Parent : Trait<String>, Marker
interface Payload<T>
interface Wire<T> : Payload<List<T>>
typealias Selected = String
interface FormerRead
interface FormerWrite
interface AfterLayer
open class Swapped : AfterLayer
object Candidate
annotation class Enabled
annotation class First
@Enabled annotation class Second
KOTLIN
# Keep the application's bytecode frozen. Only the dependency is rebuilt.
build :lib:jar
cp "$folder/lib/build/libs/lib.jar" "$installed/lib/lib.jar"
check_split '[[Int, String], 2, true, true, false]'
# A missing direct type argument fails before any optional transitive ancestor is loaded.
"$installed/bin/app" missing > "$folder/missing.txt" 2> "$folder/missing.log"
grep -Fx 'missing argument' "$folder/missing.txt"
[[ $(grep -cF 'because shared/FormerMarker is missing' "$folder/missing.log") == 0 ]]
# A shared missing declaration must produce only one warning for a single literal query.
"$installed/bin/app" branch > "$folder/branch.txt" 2> "$folder/branch.log"
grep -Fx '[FormerRead, Any, FormerWrite, Read, Collection, Iterable, Note]' "$folder/branch.txt"
[[ $(grep -cF 'Reflekt skipped shared.FormerMarker because shared/FormerMarker is missing' "$folder/branch.log") == 1 ]]
"$installed/bin/app" > "$folder/after.txt"
cat > "$folder/expected.txt" <<'EXPECTED'
read=[FormerRead, Any, FormerWrite, Read, Collection, Iterable, Note]
write=[FormerRead, Any, FormerWrite, Write, Note, MutableCollection, Iterable]
diamond=[6, [Any, Branch, DiamondLeft, DiamondRight, DiamondRoot, Knot], Set, true, true, false, true, true]
transitive=[[Any, Marker, Parent, Trait], [Any, Marker, Parent, Trait], true]
storage=7
replaced=[AfterLayer, Any, Loose, Stable, Swapped]
hidden=[[Any, Marker, Parent, Trait], [Any, Marker, Parent, Trait], true]
literal=[[Any, Marker, Parent, Trait], [Any, Marker, Parent, Trait], true]
fields=[extra, first]
children=[Child, Parent]
classes=[Child, Parent]
relations=[true, true, true]
modifiers=[false, true]
singleton=true
routes=[false, true, true]
factory=IllegalArgumentException
EXPECTED
diff -u "$folder/expected.txt" "$folder/after.txt"
# Compile against the expanded hierarchy, then downgrade only the dependency.
for variant in default disabled; do
    flags=()
    if [[ $variant == disabled ]]; then flags+=(-PdisabledOptimizations=all); fi
    build :app:installDist "${flags[@]}"
    check_split '[[String], 1, false, true, false]'
    "$installed/bin/app" > "$folder/$variant-expanded.txt"
    diff -u "$folder/expected.txt" "$folder/$variant-expanded.txt"
    cp "$folder/before.jar" "$installed/lib/lib.jar"
    check_split '[[Int, String], 2, true, true, false]'
    "$installed/bin/app" branch > "$folder/$variant-branch.txt" 2> "$folder/$variant-branch.log"
    grep -Fx '[FormerRead, Collection, Iterable, Any, FormerMarker, FormerWrite, MutableCollection, Read, Note]' "$folder/$variant-branch.txt"
    [[ $(grep -cF 'Reflekt skipped shared.FormerMarker' "$folder/$variant-branch.log") == 0 ]]
    "$installed/bin/app" > "$folder/$variant-downgrade.txt"
    diff -u "$folder/before.txt" "$folder/$variant-downgrade.txt"
done
echo "Frozen consumer observed the updated dependency on $version"
