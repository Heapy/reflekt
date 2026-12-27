package handlers

import java.util.concurrent.CompletableFuture
import kotlinx.reflect.lite.KCallable
import kotlinx.reflect.lite.full.callSuspend
import kotlinx.reflect.lite.full.primaryConstructor
import kotlinx.reflect.lite.jvm.kotlin as asLite

fun <T : Any> mirror(type: Class<T>) = type.asLite

fun replyConstructor() = checkNotNull(mirror(Reply::class.java).primaryConstructor)

fun checkOrigins(generated: Boolean, vararg handles: KCallable<*>) {
    handles.forEach { check(it.javaClass.name.startsWith("io.heapy.reflekt.lite.") == generated) { it.javaClass } }
}

// Native Lite exposes positional callSuspend only. Constructor and render still exercise callBy defaults.
suspend fun resumeHandler(fn: KCallable<*>, model: Greeting, signal: CompletableFuture<String>, text: String): String =
    fn.callSuspend(model, signal, text, "[") as String
