package io.heapy.reflekt

import io.heapy.reflekt.index.FunctionEntry
import io.heapy.reflekt.runtime.*
import kotlin.reflect.*

internal fun FunctionEntry.matches(expected: KType) = signature.matchesSignature(expected)

internal fun KType.matchesSignature(expected: KType): Boolean {
    if (this == expected) return true
    val actual = arguments
    val wanted = expected.arguments
    if (wanted.size != actual.size || wanted.isEmpty()) return false
    return actual.indices.all { i ->
        val from = actual[i].type ?: return false
        val to = wanted[i].type ?: return false
        if (i == actual.lastIndex) from.fits(to) else to.fits(from)
    }
}

private fun KType.fits(expected: KType): Boolean {
    if (this == expected) return true
    if (isMarkedNullable && !expected.isMarkedNullable) return false
    val source = classifier as? KClass<*> ?: return false
    val target = expected.classifier as? KClass<*> ?: return false
    if (!target.javaObjectType.isAssignableFrom(source.javaObjectType)) return false
    return expected.arguments.isEmpty() || indexedIsSubtypeOf(this, expected)
}

internal fun List<String>.matches(requested: Collection<KClass<out Annotation>>) =
    requested.isEmpty() || requested.any { it.qualifiedName in this }

internal fun KFunction<*>.matches(signature: KType): Boolean {
    val arguments = signature.arguments
    if (parameters.size + 1 != arguments.size) return false
    val expected = arguments.last().type ?: return false
    return indexedIsSubtypeOf(returnType, expected) && parameters.indices.all { i ->
        arguments[i].type?.let { indexedIsSubtypeOf(it, parameters[i].type) } == true
    }
}
