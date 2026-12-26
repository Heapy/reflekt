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

private fun transitive(child: KClass<*>) = listOf(
    child.allSuperclasses.map { it.simpleName }.sortedBy { it },
    child.allSupertypes.map { (it.classifier as KClass<*>).simpleName }.sortedBy { it },
    child.allSupertypes.first { it.classifier == Trait::class }.arguments.single().type?.classifier == String::class,
)

fun main() {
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
open class Parent : Trait<Int>
class Candidate
KOTLIN
build :app:installDist
installed="$folder/app/build/install/app"
cp "$installed/lib/lib.jar" "$folder/before.jar"
"$installed/bin/app" > "$folder/before.txt"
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
open class Parent : Trait<String>, Marker
object Candidate
KOTLIN
# Keep the application's bytecode frozen. Only the dependency is rebuilt.
build :lib:jar
cp "$folder/lib/build/libs/lib.jar" "$installed/lib/lib.jar"
"$installed/bin/app" > "$folder/after.txt"
cat > "$folder/expected.txt" <<'EXPECTED'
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
    "$installed/bin/app" > "$folder/$variant-expanded.txt"
    diff -u "$folder/expected.txt" "$folder/$variant-expanded.txt"
    cp "$folder/before.jar" "$installed/lib/lib.jar"
    "$installed/bin/app" > "$folder/$variant-downgrade.txt"
    diff -u "$folder/before.txt" "$folder/$variant-downgrade.txt"
done
echo "Frozen consumer observed the updated dependency on $version"
