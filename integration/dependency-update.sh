#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
version=${1:-2.5.0}
[[ "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || exit 2
folder=build/abi-$version
mkdir -p "$folder"
tar -C integration --exclude=build --exclude=.gradle --exclude=.kotlin -cf - . | tar -C "$folder" -xf -
lib=$folder/lib/src/main/kotlin/Dependency.kt
app=$folder/app/src/main/kotlin/Frozen.kt
cat > "$app" <<'KOTLIN'
package frozen

import io.heapy.reflekt.Reflekt
import kotlin.reflect.full.memberProperties
import shared.*

class Child : Parent()

fun main() {
    println("fields=" + Dependency::class.memberProperties.map { it.name }.sorted())
    println("children=" + Reflekt.subtypesOf(Marker::class).map { it.simpleName!! }.sorted())
    println("classes=" + Reflekt.classes().withSuperType<Marker>().toList().map { it.kClass.simpleName!! }.sorted())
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
open class Parent
KOTLIN
build :app:installDist
installed="$folder/app/build/install/app"
cp "$installed/lib/lib.jar" "$folder/before.jar"
"$installed/bin/app" > "$folder/before.txt"
grep -Fx 'fields=[first]' "$folder/before.txt"
grep -Fx 'children=[]' "$folder/before.txt"
cat > "$lib" <<'KOTLIN'
package shared
class Dependency(val first: Int) { val extra get() = 0 }
interface Marker
open class Parent : Marker
KOTLIN
# Keep the application's bytecode frozen. Only the dependency is rebuilt.
build :lib:jar
cp "$folder/lib/build/libs/lib.jar" "$installed/lib/lib.jar"
"$installed/bin/app" > "$folder/after.txt"
cat > "$folder/expected.txt" <<'EXPECTED'
fields=[extra, first]
children=[Child, Parent]
classes=[Child, Parent]
EXPECTED
diff -u "$folder/expected.txt" "$folder/after.txt"
# Compile against the expanded hierarchy, then downgrade only the dependency.
build :app:installDist
cp "$folder/before.jar" "$installed/lib/lib.jar"
"$installed/bin/app" > "$folder/downgrade.txt"
diff -u "$folder/before.txt" "$folder/downgrade.txt"
echo "Frozen consumer observed the updated dependency on $version"
