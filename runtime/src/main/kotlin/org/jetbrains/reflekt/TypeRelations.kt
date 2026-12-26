package org.jetbrains.reflekt

import kotlin.reflect.*
import kotlin.reflect.full.isSubtypeOf

fun indexedIsSupertypeOf(type: KType, other: KType) = indexedIsSubtypeOf(other, type)

fun indexedIsSubtypeOf(type: KType, other: KType): Boolean =
    subtype(type, other, mutableSetOf()) ?: type.isSubtypeOf(other)

// Null denotes a relation for which we have insufficient metadata. Preserve the platform operation.
private fun subtype(from: KType, to: KType, visiting: MutableSet<Pair<KType, KType>>): Boolean? {
    if (from == to) return true
    if (from.isMarkedNullable && !to.isMarkedNullable) return false
    val source = from.classifier ?: return null
    val target = to.classifier ?: return null
    if (source == target && from.arguments == to.arguments) return true
    val key = from to to
    if (!visiting.add(key)) return null
    try {
        if (source is KTypeParameter) {
            val matches = source.upperBounds.map { subtype(it, to, visiting) }
            return when {
                true in matches -> true
                null in matches -> null
                else -> false
            }
        }
        if (source !is KClass<*> || target !is KClass<*>) return null
        if (source == Nothing::class) return true
        if (!indexedIsSubclassOf(source, target)) return false
        if (to.arguments.all { it.type == null }) return true
        val actual = when {
            source == target -> from.arguments
            source in collections && target in collections && from.arguments.size == to.arguments.size -> from.arguments
            else -> {
                val facts = catalog.types[source]?.details?.values ?: return null
                val parents = facts["allSupertypes"] as? List<*> ?: return null
                val parent = parents.filterIsInstance<KType>().firstOrNull { it.classifier == target } ?: return null
                val parameters = facts["typeParameters"] as? List<*> ?: return null
                val arguments = parameters.filterIsInstance<KTypeParameter>().zip(from.arguments).toMap()
                parent.arguments.map { substitute(it, arguments) ?: return null }
            }
        }
        if (actual.size != to.arguments.size) return null
        for ((i, wanted) in to.arguments.withIndex()) {
            val expected = wanted.type ?: continue
            val given = actual[i]
            val value = given.type ?: return false
            val variance = if (wanted.variance != KVariance.INVARIANT) wanted.variance else when (target) {
                in collections, Pair::class, Triple::class -> KVariance.OUT
                Map::class -> if (i == 1) KVariance.OUT else KVariance.INVARIANT
                Comparable::class -> KVariance.IN
                Array<Any>::class -> KVariance.INVARIANT
                else -> ((catalog.types[target]?.details?.values?.get("typeParameters") as? List<*>)
                    ?.getOrNull(i) as? KTypeParameter)?.variance ?: return null
            }
            val accepts = when (variance) {
                KVariance.OUT -> given.variance != KVariance.IN && (subtype(value, expected, visiting) ?: return null)
                KVariance.IN -> given.variance != KVariance.OUT && (subtype(expected, value, visiting) ?: return null)
                KVariance.INVARIANT -> given.variance == KVariance.INVARIANT && value == expected
                null -> return null
            }
            if (!accepts) return false
        }
        return true
    } finally {
        visiting.remove(key)
    }
}

private val collections = setOf(Iterable::class, Collection::class, List::class, Set::class, Sequence::class, Iterator::class)

private fun substitute(projection: KTypeProjection, arguments: Map<KTypeParameter, KTypeProjection>): KTypeProjection? {
    val type = projection.type ?: return projection
    val classifier = type.classifier ?: return null
    if (classifier is KTypeParameter) {
        val replacement = arguments[classifier] ?: return null
        val value = replacement.type ?: return KTypeProjection.STAR
        val variance = if (projection.variance == KVariance.INVARIANT) replacement.variance else projection.variance
        val result = if (type.isMarkedNullable && !value.isMarkedNullable)
            indexedCreateType(value.classifier ?: return null, value.arguments, true) else value
        return KTypeProjection(variance, result)
    }
    if (type.arguments.isEmpty()) return projection
    val nested = type.arguments.map { substitute(it, arguments) ?: return null }
    return KTypeProjection(projection.variance, indexedCreateType(classifier, nested, type.isMarkedNullable))
}
