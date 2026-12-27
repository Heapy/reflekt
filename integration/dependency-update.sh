#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
version=${1:-2.5.0}
[[ "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || exit 2
folder=build/abi-$version
python3 integration/sync_consumer.py "$folder"
lib=$folder/lib/src/main/kotlin/Dependency.kt
app=$folder/app/src/main/kotlin/Frozen.kt
cat > "$app" <<'KOTLIN'
package frozen

import io.heapy.reflekt.Reflekt
import kotlin.reflect.KClass
import kotlin.reflect.full.allSuperclasses
import kotlin.reflect.full.allSupertypes
import kotlin.reflect.full.isSubtypeOf
import kotlin.reflect.typeOf
import kotlin.reflect.full.isSubclassOf
import kotlin.reflect.full.isSuperclassOf
import kotlin.reflect.full.memberProperties
import shared.*

class Child : Parent()
class DiamondChild : Branch<String>()
class SplitChild : ChangingParent(), ChosenSide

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
    println("diamond=" + diamond(DiamondChild::class))
    println("transitive=" + transitive(Child::class))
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
}
KOTLIN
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
open class Parent : Trait<Int>
class Candidate
KOTLIN
build :app:installDist
installed="$folder/app/build/install/app"
cp "$installed/lib/lib.jar" "$folder/before.jar"
# The frozen class file keeps the old alias expansion. A changed parent can add another projection.
check_split() {
    "$installed/bin/app" split > "$folder/split.txt"
    diff -u <(printf '%s\n' "$1") "$folder/split.txt"
}
check_split '[[Int], 1, true, false, false]'
"$installed/bin/app" > "$folder/before.txt"
grep -Fx 'diamond=[6, [Any, Branch, DiamondLeft, DiamondRight, DiamondRoot, Knot], List, true, true, true, false, true]' "$folder/before.txt"
grep -Fx 'transitive=[[Any, Parent, Trait], [Any, Parent, Trait], false]' "$folder/before.txt"
grep -Fx 'literal=[[Any, Parent, Trait], [Any, Parent, Trait], false]' "$folder/before.txt"
grep -Fx 'fields=[first]' "$folder/before.txt"
grep -Fx 'children=[]' "$folder/before.txt"
grep -Fx 'relations=[false, false, false]' "$folder/before.txt"
grep -Fx 'modifiers=[true, false]' "$folder/before.txt"
grep -Fx 'singleton=false' "$folder/before.txt"
cat > "$lib" <<'KOTLIN'
package shared
open class Dependency(val first: Int) { val extra get() = 0 }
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
open class Parent : Trait<String>, Marker
object Candidate
KOTLIN
# Keep the application's bytecode frozen. Only the dependency is rebuilt.
build :lib:jar
cp "$folder/lib/build/libs/lib.jar" "$installed/lib/lib.jar"
check_split '[[Int, String], 2, true, true, false]'
"$installed/bin/app" > "$folder/after.txt"
cat > "$folder/expected.txt" <<'EXPECTED'
diamond=[6, [Any, Branch, DiamondLeft, DiamondRight, DiamondRoot, Knot], Set, true, true, false, true, true]
transitive=[[Any, Marker, Parent, Trait], [Any, Marker, Parent, Trait], true]
literal=[[Any, Marker, Parent, Trait], [Any, Marker, Parent, Trait], true]
fields=[extra, first]
children=[Child, Parent]
classes=[Child, Parent]
relations=[true, true, true]
modifiers=[false, true]
singleton=true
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
    "$installed/bin/app" > "$folder/$variant-downgrade.txt"
    diff -u "$folder/before.txt" "$folder/$variant-downgrade.txt"
done
echo "Frozen consumer observed the updated dependency on $version"
