package io.heapy.reflekt

import io.heapy.reflekt.index.FunctionEntry
import io.heapy.reflekt.runtime.*
import kotlin.reflect.*

internal fun FunctionEntry.matches(expected: KType) = function.matches(expected, signature)

internal fun KType.matchesSignature(expected: KType): Boolean {
    if (this == expected) return true
    val actual = arguments
    return expected.accepts(actual.size - 1) { actual[it].type }
}

// FunctionN is contravariant in its parameters and covariant in its result.
private inline fun KType.accepts(arity: Int, actualAt: (Int) -> KType?): Boolean {
    val wanted = arguments
    if (arity < 0) return false
    // Function<R> and KFunction<R> constrain only the result. Their single projection does not mean Function0.
    val resultOnly = classifier == Function::class || classifier == KFunction::class
    if (wanted.lastIndex != (if (resultOnly) 0 else arity)) return false
    for (i in wanted.indices) {
        val expected = wanted[i].type ?: continue
        val slot = if (resultOnly) arity else i
        val actual = actualAt(slot) ?: return false
        if (actual == expected) continue
        val matches = if (slot == arity) indexedIsSubtypeOf(actual, expected) else indexedIsSubtypeOf(expected, actual)
        if (!matches) return false
    }
    return true
}

internal fun List<String>.matches(requested: Collection<KClass<out Annotation>>) =
    requested.isEmpty() || requested.any { it.qualifiedName in this }

internal fun KFunction<*>.matches(signature: KType, indexed: KType? = null): Boolean {
    // A user-defined subtype of FunctionN can share every type argument without being implemented by this handle.
    if ((signature.classifier as? KClass<*>)?.isInstance(this) != true) return false
    if (indexed != null) return indexed.matchesSignature(signature)
    val inputs = parameters
    return signature.accepts(inputs.size) { i -> if (i == inputs.size) returnType else inputs[i].type }
}
