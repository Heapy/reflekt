package io.heapy.reflekt.metadata

import io.heapy.reflekt.invocation.sharedFunction
import io.heapy.reflekt.invocation.invocationFailure
import kotlin.reflect.KClass
import kotlin.reflect.KType

// The Kotlin owner identifies the reference, but the JVM methods are declared by Object.
// FunctionN.invoke bypasses the reflective binder and needs its own target boundary.
private inline fun invokeAny(receiver: Any?, call: (Any) -> Any?): Any? {
    val value = receiver ?: throw NullPointerException()
    return try { call(value) } catch (failure: Throwable) { throw invocationFailure(failure) }
}

internal fun MetadataBuilder.inherited(name: String, signature: KType, flags: Int) {
    val owner = signature.arguments.first().type!!.classifier as KClass<*>
    when (name) {
        "equals" -> {
            val fn = sharedFunction(owner, name, "equals(Ljava/lang/Object;)Z") { value: Any?, other: Any? ->
                invokeAny(value) { it.equals(other) }
            }
            add(fn, signature, flags, emptyList()) { it[0]!!.equals(it[1]) }
        }
        "hashCode" -> {
            val fn = sharedFunction(owner, name, "hashCode()I") { value: Any? -> invokeAny(value) { it.hashCode() } }
            add(fn, signature, flags, emptyList()) { it[0]!!.hashCode() }
        }
        "toString" -> {
            val fn = sharedFunction(owner, name, "toString()Ljava/lang/String;") { value: Any? ->
                invokeAny(value) { it.toString() }
            }
            add(fn, signature, flags, emptyList()) { it[0]!!.toString() }
        }
        else -> error("Unknown inherited method $name")
    }
}
