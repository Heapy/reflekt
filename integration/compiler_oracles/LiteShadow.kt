package kotlinx.reflect.lite.jvm

import kotlinx.reflect.lite.KClass

class Anchor
private var reads = 0

val <T : CharSequence> Class<T>.kotlin: KClass<T>?
    get() {
        reads += 1
        return null
    }

fun main() {
    val anchor = Anchor::class.java.kotlin.isFinal
    val token: KClass<String>? = String::class.java.kotlin
    println("lite.shadow|$anchor|${token == null}|$reads")
}
