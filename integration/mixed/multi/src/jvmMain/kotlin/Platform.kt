package mixed

import kotlin.reflect.KClass
import kotlin.reflect.full.primaryConstructor

class Platform(val name: String = "JVM")
fun <T : Any> build(type: KClass<T>): T = type.primaryConstructor!!.callBy(emptyMap())

fun main() {
    check(build(Common::class).number == 42)
    check(build(Platform::class).name == "JVM")
    check(shared()["mixed.Common"]?.type == Common::class)
    println("Multiplatform bootstrap OK")
}
