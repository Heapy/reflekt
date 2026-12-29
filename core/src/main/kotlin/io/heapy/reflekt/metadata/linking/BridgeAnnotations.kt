package io.heapy.reflekt.metadata.linking

import io.heapy.reflekt.metadata.immutableCopy
import java.lang.invoke.MethodType
import java.lang.reflect.AnnotatedElement
import java.lang.reflect.Method
import kotlin.jvm.internal.CallableReference
import kotlin.jvm.internal.RepeatableContainer
import kotlin.reflect.KCallable

/**
 * A replaceable parent may carry a private annotation that the child index cannot
 * legally copy. Only its JVM bridge still has the values from the original build.
 * Inspect that class once during linking. Never retain a Method in published metadata.
 */
internal class BridgeLookup(private val owner: Class<*>) {
    private var methods: Map<String, Method>? = null

    fun find(key: KCallable<*>, setter: Boolean = false): BridgeAnnotations? {
        val signature = (key as? CallableReference)?.signature ?: return null
        val target = if (setter) setterSignature(signature) ?: return null else signature
        val bridges = methods ?: owner.declaredMethods.filter { it.isBridge }.associateBy {
            it.name + MethodType.methodType(it.returnType, it.parameterTypes).toMethodDescriptorString()
        }.also { methods = it }
        return bridges[target]?.let(::BridgeAnnotations)
    }

    // Both accessors use the getter reference. Its return type becomes the last
    // setter argument, after any context and extension receivers.
    private fun setterSignature(signature: String): String? {
        val stem = when {
            signature.startsWith("get") -> signature.substring(3)
            signature.startsWith("is") -> signature.substring(2)
            else -> return null
        }
        return "set" + stem.replace(")", "") + ")V"
    }
}

internal class BridgeAnnotations(private val method: Method) {
    private val parameters = method.parameters

    fun declaration() = method.snapshot()
    fun parameter(index: Int) = parameters[index - 1].snapshot()

    // Kotlin expands its own repeatable containers in place. Custom Java
    // containers remain ordinary annotations in KAnnotatedElement.annotations.
    private fun AnnotatedElement.snapshot(): List<Annotation> {
        val result = mutableListOf<Annotation>()
        for (annotation in declaredAnnotations) {
            val type = annotation.annotationClass.java
            if (type.isAnnotationPresent(RepeatableContainer::class.java)) {
                val repeated = type.declaringClass.asSubclass(Annotation::class.java)
                result.addAll(getDeclaredAnnotationsByType(repeated))
            } else result.add(annotation)
        }
        return result.immutableCopy()
    }
}
