package io.heapy.reflekt.types

import io.heapy.reflekt.index.indexedEntry
import kotlin.reflect.*

private typealias Visiting = MutableSet<Pair<KType, KType>>

public fun resolveSubtype(type: KType, other: KType): Boolean? =
    subtype(type, other, mutableSetOf())

// Null denotes a relation for which we have insufficient metadata. Preserve the platform operation.
private fun subtype(from: KType, to: KType, visiting: Visiting): Boolean? {
    if (from == to) return true
    if (from.isMarkedNullable && !to.isMarkedNullable) return false
    val source = from.classifier ?: return null
    val target = to.classifier ?: return null
    if (source == target && from.arguments == to.arguments) return true
    val key = from to to
    if (!visiting.add(key)) return null
    return try {
        when {
            source is KTypeParameter -> boundsMatch(source.upperBounds, to, visiting)
            source is KClass<*> && target is KClass<*> -> classSubtype(source, from, target, to, visiting)
            else -> null
        }
    } finally {
        visiting.remove(key)
    }
}

private fun boundsMatch(bounds: List<KType>, expected: KType, visiting: Visiting): Boolean? {
    var result: Boolean? = false
    for (bound in bounds) {
        when (subtype(bound, expected, visiting)) {
            true -> return true
            null -> result = null
            false -> Unit
        }
    }
    return result
}

private fun classSubtype(source: KClass<*>, from: KType, target: KClass<*>, to: KType, visiting: Visiting): Boolean? {
    if (source == Nothing::class) return true
    // JVM array classes include their component type. Kotlin subtyping uses the projection instead.
    val arrays = source.java.isArray && target.java.isArray && from.arguments.size == 1 && to.arguments.size == 1
    if (!arrays && !target.javaObjectType.isAssignableFrom(source.javaObjectType)) return false
    if (to.arguments.all { it.type == null }) return true
    if (source == target || arrays ||
        source in collections && target in collections && from.arguments.size == to.arguments.size
    ) return projectionsMatch(target, from.arguments, to.arguments, arrays, visiting)
    return inheritedMatch(source, from.arguments, target, to.arguments, visiting)
}

private fun projectionsMatch(
    target: KClass<*>, actual: List<KTypeProjection>, expectedTypes: List<KTypeProjection>, arrays: Boolean, visiting: Visiting,
): Boolean? {
    if (actual.size != expectedTypes.size) return null
    for ((i, wanted) in expectedTypes.withIndex()) {
        val expected = wanted.type ?: continue
        val variance = if (wanted.variance == KVariance.INVARIANT)
            target.declaredVariance(i, actual.lastIndex, arrays) else wanted.variance
        val accepts = projectionMatches(actual[i], target, i, variance ?: return null, expected, visiting)
        if (accepts != true) return accepts
    }
    return true
}

private fun inheritedMatch(
    source: KClass<*>, arguments: List<KTypeProjection>, target: KClass<*>,
    expected: List<KTypeProjection>, visiting: Visiting,
): Boolean? {
    val facts = indexedEntry(source)?.details ?: return null
    val bindings = facts.typeParameters?.bind(arguments) ?: return null
    var found = false
    var result: Boolean? = false
    // Replacing a dependency can leave two different projections of the same ancestor in a frozen child.
    for (parent in facts.allSupertypes ?: return null) {
        if (parent.classifier != target) continue
        found = true
        val actual = parent.projectArguments(bindings)
        when (actual?.let { projectionsMatch(target, it, expected, false, visiting) }) {
            true -> return true
            null -> result = null
            false -> Unit
        }
    }
    return if (found) result else null
}

private fun KType.projectArguments(bindings: Map<KTypeParameter, KTypeProjection>): List<KTypeProjection>? =
    arguments.map { substitute(it, bindings) ?: return null }

private fun KClass<*>.declaredVariance(index: Int, last: Int, arrays: Boolean): KVariance? = when {
    this in collections || this == Pair::class || this == Triple::class -> KVariance.OUT
    this == Map::class -> if (index == 1) KVariance.OUT else KVariance.INVARIANT
    this == Comparable::class -> KVariance.IN
    arrays -> KVariance.INVARIANT
    qualifiedName == "kotlin.Function$last" -> if (index == last) KVariance.OUT else KVariance.IN
    else -> parameter(index)?.variance
}

private fun projectionMatches(
    given: KTypeProjection, target: KClass<*>, index: Int, variance: KVariance, expected: KType, visiting: Visiting,
): Boolean? {
    val value = given.type
    if (value == null || given.variance == KVariance.IN && variance == KVariance.OUT) {
        if (variance != KVariance.OUT) return false
        // A star can be read as its declared upper bound, or Any? for an unbounded parameter.
        val bounds = target.parameter(index)?.upperBounds ?: listOf(typeOf<Any?>())
        return boundsMatch(bounds, expected, visiting)
    }
    return when (variance) {
        KVariance.OUT -> subtype(value, expected, visiting)
        KVariance.IN -> if (given.variance == KVariance.OUT) false else subtype(expected, value, visiting)
        KVariance.INVARIANT -> given.variance == KVariance.INVARIANT && value == expected
    }
}

private fun KClass<*>.parameter(index: Int): KTypeParameter? =
    indexedEntry(this)?.details?.typeParameters?.getOrNull(index)

private val collections = setOf(Iterable::class, Collection::class, List::class, Set::class, Sequence::class, Iterator::class)
