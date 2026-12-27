#!/usr/bin/env bash
# No annotation defaults or compiler plugins. Kotlin copies annotations to delegated members.
set -euo pipefail
mkdir -p build/upstream
out=$(mktemp -d build/upstream/annotation-delegation.XXXXXX)
echo "artifacts $out"
cd "$out"
cat > Service.kt <<'KOTLIN'
package api
import kotlin.reflect.KClass

class Visible
annotation class Marker(val type: KClass<*>, val values: Array<KClass<*>>)
interface Service {
    @Marker(Array<Visible>::class, [Array<Array<Visible>>::class, Array<Int>::class, IntArray::class])
    fun apply(@Marker(Array<Visible>::class, [Array<Array<Visible>>::class, Array<Int>::class, IntArray::class]) input: String): String
    @get:Marker(Array<Visible>::class, [Array<Array<Visible>>::class, Array<Int>::class, IntArray::class])
    val tag: String
}
KOTLIN
cat > Client.kt <<'KOTLIN'
package client
import api.*

class Delegate(service: Service) : Service by service

fun main(args: Array<String>) {
    val lane = args.single()
    val original = listOf("api.Visible[]", "api.Visible[][]", "java.lang.Integer[]", "int[]")
    val erased = listOf("api.Visible", "api.Visible", "int", "int[]")
    for (owner in listOf(Service::class.java, Delegate::class.java)) {
        val method = owner.getDeclaredMethod("apply", String::class.java)
        val getter = owner.getDeclaredMethod("getTag")
        val expected = if (lane == "separate" && owner == Delegate::class.java) erased else original
        for (target in listOf<java.lang.reflect.AnnotatedElement>(method, method.parameters.single(), getter)) {
            val marker = target.getDeclaredAnnotation(Marker::class.java)
            val actual = (listOf(marker.type) + marker.values).map { it.java.typeName }
            println("$lane ${owner.simpleName} $target $actual")
            check(actual == expected)
        }
    }
}
KOTLIN
kotlinc Service.kt Client.kt -d together
kotlin -classpath together client.ClientKt together
kotlinc Service.kt -d api.jar
kotlinc Client.kt -classpath api.jar -d separate
kotlin -classpath api.jar:separate client.ClientKt separate
