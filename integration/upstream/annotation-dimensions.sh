#!/usr/bin/env bash
# Run with matching kotlinc and kotlin on PATH. Only the library boundary changes.
set -euo pipefail
mkdir -p build/upstream
out=$(mktemp -d build/upstream/annotation-dimensions.XXXXXX)
echo "artifacts $out"
cd "$out"
cat > Marker.kt <<'KOTLIN'
package api
import kotlin.reflect.KClass

class Visible
annotation class Marker(
    val type: KClass<*> = Array<Visible>::class,
    val many: Array<KClass<*>> = [Array<Visible>::class, Array<Array<Visible>>::class],
    val strings: KClass<*> = Array<String>::class,
    val ints: KClass<*> = IntArray::class,
    val raw: KClass<*> = Array::class,
    val matrix: KClass<*> = Array<Array<Any>>::class,
)
KOTLIN
cat > Client.kt <<'KOTLIN'
package client
import api.Marker

@Marker class Sample

fun names(marker: Marker) =
    (listOf(marker.type) + marker.many + marker.strings + marker.ints + marker.raw + marker.matrix).map { it.java.typeName }

fun main(args: Array<String>) {
    val lane = args.single()
    val declared = names(Sample::class.java.getDeclaredAnnotation(Marker::class.java))
    val direct = names(Marker())
    println("$lane declared $declared")
    println("$lane direct   $direct")
    check(declared == listOf(
        "api.Visible[]", "api.Visible[]", "api.Visible[][]", "java.lang.String[]", "int[]",
        "java.lang.Object[]", "java.lang.Object[][]",
    ))
    val erased = listOf(
        "api.Visible", "api.Visible", "api.Visible", "java.lang.String", "int[]",
        "java.lang.Object", "java.lang.Object",
    )
    check(direct == if (lane == "together") declared else erased)
}
KOTLIN
kotlinc Marker.kt Client.kt -d together
kotlin -classpath together client.ClientKt together
kotlinc Marker.kt -d api.jar
kotlinc Client.kt -classpath api.jar -d separate
kotlin -classpath api.jar:separate client.ClientKt separate
