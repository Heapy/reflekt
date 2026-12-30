package io.heapy.reflekt.metadata.linking

import io.heapy.reflekt.invocation.DeferredAnnotations
import io.heapy.reflekt.metadata.JvmMemberSignatures
import io.heapy.reflekt.metadata.immutableCopy
import java.lang.reflect.AnnotatedElement
import java.lang.reflect.Method
import kotlin.jvm.internal.CallableReference
import kotlin.jvm.internal.RepeatableContainer
import kotlin.reflect.KCallable

/**
 * A replaceable parent may carry a private annotation that the child index cannot
 * legally copy. Only its JVM bridge still has the values from the original build.
 * Match descriptors during linking. Keep only the class and signature for a later read.
 */
internal class BridgeLookup(private val owner: Class<*>) {
    private var methods: Set<String>? = null

    fun find(key: KCallable<*>, setter: Boolean = false): BridgeAnnotations? {
        val signature = (key as? CallableReference)?.signature ?: return null
        val target = if (setter) JvmMemberSignatures.setter(signature) ?: return null else signature
        val bridges = methods ?: owner.declaredMethods.filter { it.isBridge }
            .mapTo(mutableSetOf(), JvmMemberSignatures::of).also { methods = it }
        return if (target in bridges) BridgeAnnotations(owner, target) else null
    }
}

internal class BridgeAnnotations(private val owner: Class<*>, private val signature: String) {
    private fun method(): Method = owner.declaredMethods.first { it.isBridge && JvmMemberSignatures.of(it) == signature }

    fun declaration(): List<Annotation> = DeferredAnnotations(null) { method().snapshot() }
    fun parameter(index: Int): List<Annotation> = DeferredAnnotations(null) { method().parameters[index - 1].snapshot() }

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
