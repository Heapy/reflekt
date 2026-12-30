package io.heapy.reflekt.invocation

import kotlin.reflect.KClass
import kotlin.reflect.KType

// Resolving a JVM caller checks for value-class adapters. Reading @JvmInline
// parses the same JVM annotation table as kotlin.Metadata. Raw typed invokes
// never request the caller, even when they share this declaration.
internal class CallerHeaders(
    signature: KType, private val constructor: Boolean, instance: Boolean, jvmDispatch: Boolean,
    unavailable: (() -> Nothing)? = null,
) {
    val descriptorConstructor = constructor && !jvmDispatch
    private val slots = signature.arguments
    private val start = if (instance) 1 else 0

    // Enum initialization can reenter reflection. Publish only successful reads.
    private val ready by lazy(LazyThreadSafetyMode.PUBLICATION) {
        unavailable?.invoke()
        var result = if (constructor) null else slots.last().type
        for (i in start until slots.lastIndex) {
            // The first value parameter requiring an adapter selects the return
            // boxer before the adapter resolves the rest of the input unboxers.
            if (slots[i].type?.inlineClass(constructor) == true && result != null) {
                result.inlineClass()
                result = null
            }
        }
        result?.inlineClass()
        Unit
    }

    fun read() = ready

    // callBy examines optional types in order before asking for a Java placeholder.
    fun prepareDefault(index: Int) {
        slots[index].type?.inlineClass()
    }

    // Rendering a missing parameter walks the Kotlin types, including type
    // arguments, without selecting a method or a value-class caller.
    fun describe() {
        val end = if (constructor) slots.lastIndex else slots.size
        for (i in start until end) slots[i].type?.describeType()
    }

    private fun KType.describeType() {
        inlineClass()
        for (argument in arguments) argument.type?.describeType()
    }

    private fun KType.inlineClass(erased: Boolean = false): Boolean {
        val type = if (erased) erasedClass() else (classifier as? KClass<*>)?.java
        return type?.classLoader != null && type.getAnnotation(JvmInline::class.java) != null
    }
}
