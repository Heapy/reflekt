package io.heapy.reflekt

import kotlin.jvm.internal.FunctionReferenceImpl
import kotlin.reflect.KClass
import kotlin.reflect.KType
import io.heapy.reflekt.platform.fallback

/** Shared adapters live in the runtime loader. Their declaring class owns the indexed metadata. */
internal interface DeclaredReference {
    val declaringClass: Class<*>
}

// Keep the owner and JVM signature of a compiler reference. The three virtual calls are shared
// across classes, including classes whose subclasses provide a more specific implementation.
private class Equals(override val declaringClass: Class<*>) :
    FunctionReferenceImpl(2, declaringClass, "equals", "equals(Ljava/lang/Object;)Z", 0), DeclaredReference, (Any, Any?) -> Any? {
    override fun invoke(receiver: Any, other: Any?) = declaringClass.cast(receiver).equals(other)
}

private class HashCode(override val declaringClass: Class<*>) :
    FunctionReferenceImpl(1, declaringClass, "hashCode", "hashCode()I", 0), DeclaredReference, (Any) -> Any? {
    override fun invoke(receiver: Any) = declaringClass.cast(receiver).hashCode()
}

private class ToString(override val declaringClass: Class<*>) :
    FunctionReferenceImpl(1, declaringClass, "toString", "toString()Ljava/lang/String;", 0), DeclaredReference, (Any) -> Any? {
    override fun invoke(receiver: Any) = declaringClass.cast(receiver).toString()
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
    val owner = (signature.arguments.first().type!!.classifier as KClass<*>).java
    when (name) {
        "equals" -> {
            val fn = Equals(owner)
            add(fn, signature, flags, emptyList()) { fn(it[0]!!, it[1]) }
        }
        "hashCode" -> {
            val fn = HashCode(owner)
            add(fn, signature, flags, emptyList()) { fn(it[0]!!) }
        }
        "toString" -> {
            val fn = ToString(owner)
            add(fn, signature, flags, emptyList()) { fn(it[0]!!) }
        }
        "clone", "finalize" -> {
            val fn = ProtectedEnumMethod(owner, name)
            add(fn, signature, flags, emptyList()) { fn.invokeOpened(it[0]!!) }
        }
        else -> error("Unknown inherited method $name")
    }
}
