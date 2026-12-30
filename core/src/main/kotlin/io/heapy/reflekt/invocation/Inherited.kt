package io.heapy.reflekt.invocation

import io.heapy.reflekt.platform.PlatformFallback
import kotlin.jvm.internal.FunctionReferenceImpl

/** These JVM methods are visible to reflection, but java.base normally forbids access. */
internal class ProtectedEnumMethod(@JvmField val declaringClass: Class<*>, name: String) :
    FunctionReferenceImpl(1, declaringClass, name, if (name == "clone") "clone()Ljava/lang/Object;" else "finalize()V", 0) {
    val isFinalizer get() = name == "finalize"

    companion object {
        // Full hides the deprecated platform declaration. K2 can still emit the
        // override, and the application's Java version property can be changed.
        val hideFinalizer = try {
            Enum::class.java.getDeclaredMethod("finalize").isAnnotationPresent(java.lang.Deprecated::class.java)
        } catch (_: NoSuchMethodException) {
            true
        }
    }

    fun checkAccess() {
        val base = Enum::class.java.module
        if (!base.isOpen("java.lang", javaClass.module)) {
            throw java.lang.reflect.InaccessibleObjectException("Module java.base does not open java.lang to Reflekt")
        }
    }

    // Only an explicitly opened JVM with Full can execute these non-public JDK methods.
    fun invokeOpened(receiver: Any, fallback: PlatformFallback): Any? {
        val handle = FunctionReferenceImpl(1, declaringClass, name, signature, 0)
        fallback.setAccessible(handle, true)
        return handle.call(receiver)
    }
}

internal object ObjectMethods {
    private const val EQUALS = "equals(Ljava/lang/Object;)Z"
    private const val HASH_CODE = "hashCode()I"
    private const val TO_STRING = "toString()Ljava/lang/String;"

    fun descriptor(name: String): String = when (name) {
        "equals" -> EQUALS
        "hashCode" -> HASH_CODE
        "toString" -> TO_STRING
        else -> error("Unknown inherited method $name")
    }

    fun body(signature: String): ((Arguments) -> Any?)? = when (signature) {
        EQUALS -> { args -> args[0]!!.equals(args[1]) }
        HASH_CODE -> { args -> args[0]!!.hashCode() }
        TO_STRING -> { args -> args[0]!!.toString() }
        else -> null
    }
}
