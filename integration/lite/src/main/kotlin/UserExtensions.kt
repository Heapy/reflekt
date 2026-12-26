package kotlinx.reflect.lite.jvm

import kotlinx.reflect.lite.KFunction
import java.lang.reflect.Method

private var reads = 0
private class Text : CharSequence by "value"

// The erased receiver matches Lite's KFunction<*>. Overload resolution chose user code.
val KFunction<String>.javaMethod: Method?
    get() {
        reads++
        return null
    }

fun userExtension(fn: KFunction<String>) {
    val result = fn.javaMethod
    val failure = runCatching { Text::class.java.kotlin.isFinal }.exceptionOrNull()
    check(result == null && reads == 1 && failure?.message == "user class conversion")
    println("lite extension " + listOf(result == null, reads, failure?.message))
}

private val <T : CharSequence> Class<T>.kotlin: kotlinx.reflect.lite.KClass<T>
    get() = error("user class conversion")
