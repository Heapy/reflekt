package io.heapy.reflekt.invocation

import kotlin.reflect.KClass
import kotlin.reflect.KType

// Full checks for value-class adapters when resolving a JVM caller. The JVM
// reads the entire annotation table while looking up kotlin.Metadata. A raw
// typed invoke never requests the caller, even when it shares this declaration.
internal class CallerHeaders(
    signature: KType, constructor: Boolean, instance: Boolean, jvmDispatch: Boolean,
) {
    val descriptorConstructor = constructor && !jvmDispatch

    // Enum initialization can reenter reflection. Publish only successful reads.
    private val ready by lazy(LazyThreadSafetyMode.PUBLICATION) {
        val slots = signature.arguments
        val start = if (instance) 1 else 0
        val end = if (constructor) slots.lastIndex else slots.size
        for (i in start until end) {
            val type = slots[i].type ?: continue
            val classifier = if (constructor) type.erasedClass() else (type.classifier as? KClass<*>)?.java
            if (classifier?.classLoader != null) classifier.getAnnotation(Metadata::class.java)
        }
    }

    fun read() = ready
}
