package io.heapy.reflekt

import kotlin.jvm.internal.FunctionReferenceImpl
import kotlin.reflect.KClass
import kotlin.reflect.KType
import io.heapy.reflekt.platform.fallback

/** Shared adapters live in the runtime loader. Their declaring class owns the indexed metadata. */
internal interface DeclaredReference {
    val declaringClass: Class<*>
}

// The Kotlin owner identifies the reference, but the JVM methods are declared by Object.
// FunctionN.invoke bypasses the reflective binder and needs its own target boundary.
private inline fun invokeAny(receiver: Any?, call: (Any) -> Any?): Any? {
    val value = receiver ?: throw NullPointerException()
    return try { call(value) } catch (failure: Throwable) { throw invocationFailure(failure) }
}

/** These JVM methods are visible to reflection, but java.base normally forbids access. */
internal class ProtectedEnumMethod(override val declaringClass: Class<*>, name: String) :
    FunctionReferenceImpl(1, declaringClass, name, if (name == "clone") "clone()Ljava/lang/Object;" else "finalize()V", 0), DeclaredReference {
    fun checkAccess() {
        val base = Enum::class.java.module
        if (!base.isOpen("java.lang", javaClass.module)) {
            throw java.lang.reflect.InaccessibleObjectException("Module java.base does not open java.lang to Reflekt")
        }
    }

    // Only an explicitly opened JVM with Full can execute these non-public JDK methods.
    fun invokeOpened(receiver: Any): Any? {
        val handle = FunctionReferenceImpl(1, declaringClass, name, signature, 0)
        fallback.setAccessible(handle, true)
        return handle.call(receiver)
    }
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
        "clone", "finalize" -> {
            val fn = ProtectedEnumMethod(owner.java, name)
            add(fn, signature, flags, emptyList()) { fn.invokeOpened(it[0]!!) }
        }
        else -> error("Unknown inherited method $name")
    }
}
