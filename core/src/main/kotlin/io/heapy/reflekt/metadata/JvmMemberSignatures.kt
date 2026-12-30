package io.heapy.reflekt.metadata

import java.lang.invoke.MethodType
import java.lang.reflect.Method

internal object JvmMemberSignatures {
    fun of(method: Method): String =
        method.name + MethodType.methodType(method.returnType, method.parameterTypes).toMethodDescriptorString()

    // Both accessors use the getter reference. Its return type becomes the last
    // setter argument, after any context and extension receivers.
    fun setter(signature: String): String? {
        val stem = when {
            signature.startsWith("get") -> signature.substring(3)
            signature.startsWith("is") -> signature.substring(2)
            else -> return null
        }
        return "set" + stem.replace(")", "") + ")V"
    }

    fun property(signature: String): String =
        signature.substringBefore('(') + "\$annotations(" + signature.substringAfter('(').substringBefore(')') + ")V"
}
