package io.heapy.reflekt

import kotlin.jvm.internal.FunctionReferenceImpl
import kotlin.reflect.KClass
import kotlin.reflect.KType

// Keep the owner and JVM signature of a compiler reference. The three virtual calls are shared
// across classes, including classes whose subclasses provide a more specific implementation.
private class Equals(private val owner: Class<*>) :
    FunctionReferenceImpl(2, owner, "equals", "equals(Ljava/lang/Object;)Z", 0), (Any, Any?) -> Any? {
    override fun invoke(receiver: Any, other: Any?) = owner.cast(receiver).equals(other)
}

private class HashCode(private val owner: Class<*>) :
    FunctionReferenceImpl(1, owner, "hashCode", "hashCode()I", 0), (Any) -> Any? {
    override fun invoke(receiver: Any) = owner.cast(receiver).hashCode()
}

private class ToString(private val owner: Class<*>) :
    FunctionReferenceImpl(1, owner, "toString", "toString()Ljava/lang/String;", 0), (Any) -> Any? {
    override fun invoke(receiver: Any) = owner.cast(receiver).toString()
}

internal fun Details.inherited(name: String, signature: KType, flags: String) {
    val owner = (signature.arguments.first().type!!.classifier as KClass<*>).java
    when (name) {
        "equals" -> {
            val fn = Equals(owner)
            add(fn, signature, flags, emptyList()) { fn(it.value(0)!!, it.value(1)) }
        }
        "hashCode" -> {
            val fn = HashCode(owner)
            add(fn, signature, flags, emptyList()) { fn(it.value(0)!!) }
        }
        "toString" -> {
            val fn = ToString(owner)
            add(fn, signature, flags, emptyList()) { fn(it.value(0)!!) }
        }
        else -> error("Unknown Any method $name")
    }
}
