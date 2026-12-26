package io.heapy.reflekt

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
        // JVM array classes include their component type. Kotlin subtyping uses the projection instead.
        val arrays = source.java.isArray && target.java.isArray && from.arguments.size == 1 && to.arguments.size == 1
        if (!arrays && !indexedIsSubclassOf(source, target)) return false
        if (to.arguments.all { it.type == null }) return true
        val actual = when {
            source == target || arrays -> from.arguments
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
            val variance = when {
                wanted.variance != KVariance.INVARIANT -> wanted.variance
                target in collections || target == Pair::class || target == Triple::class -> KVariance.OUT
                target == Map::class -> if (i == 1) KVariance.OUT else KVariance.INVARIANT
                target == Comparable::class -> KVariance.IN
                arrays -> KVariance.INVARIANT
                target.qualifiedName == "kotlin.Function${actual.lastIndex}" ->
                    if (i == actual.lastIndex) KVariance.OUT else KVariance.IN
                else -> target.parameter(i)?.variance ?: return null
            }
            val value = given.type
            if (value == null || given.variance == KVariance.IN && variance == KVariance.OUT) {
                if (variance != KVariance.OUT) return false
                // A star can be read as its declared upper bound, or Any? for an unbounded parameter.
                val bounds = target.parameter(i)?.upperBounds ?: listOf(typeOf<Any?>())
                val matches = bounds.map { subtype(it, expected, visiting) }
                if (true in matches) continue
                return if (null in matches) null else false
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

private fun KClass<*>.parameter(index: Int): KTypeParameter? =
    (catalog.types[this]?.details?.values?.get("typeParameters") as? List<*>)?.getOrNull(index) as? KTypeParameter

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
