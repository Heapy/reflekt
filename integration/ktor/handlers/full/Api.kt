package handlers

import java.util.concurrent.CompletableFuture
import kotlin.reflect.KCallable
import kotlin.reflect.full.callSuspendBy
import kotlin.reflect.full.primaryConstructor

fun <T : Any> mirror(type: Class<T>) = type.kotlin

fun replyConstructor() = checkNotNull(mirror(Reply::class.java).primaryConstructor)

fun checkOrigins(generated: Boolean, vararg handles: KCallable<*>) {
    handles.forEach { check(it.javaClass.name.startsWith("kotlin.reflect.jvm.internal.") != generated) { it.javaClass } }
}

suspend fun resumeHandler(fn: KCallable<*>, model: Greeting, signal: CompletableFuture<String>, text: String): String =
    fn.callSuspendBy(mapOf(fn.parameters[0] to model, fn.parameters[1] to signal, fn.parameters[2] to text)) as String
