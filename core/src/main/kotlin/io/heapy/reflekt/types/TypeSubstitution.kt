package io.heapy.reflekt.types

import io.heapy.reflekt.indexedEntry
import kotlin.reflect.*

public fun projectType(classifier: KClassifier, arguments: List<KTypeProjection>, nullable: Boolean): KType {
    if (classifier is KClass<*>) {
        val parameters = indexedEntry(classifier)?.details?.typeParameters
        if (parameters != null) require(arguments.size == parameters.size) {
            "$classifier expects ${parameters.size} type arguments, got ${arguments.size}"
        }
        val projections = arguments.toTypedArray()
        return if (nullable) kotlin.jvm.internal.Reflection.nullableTypeOf(classifier.java, *projections)
            else kotlin.jvm.internal.Reflection.typeOf(classifier.java, *projections)
    }
    require(arguments.isEmpty())
    return if (nullable) kotlin.jvm.internal.Reflection.nullableTypeOf(classifier)
        else kotlin.jvm.internal.Reflection.typeOf(classifier)
}

internal fun substitute(projection: KTypeProjection, arguments: Map<KTypeParameter, KTypeProjection>): KTypeProjection? {
    val type = projection.type ?: return projection
    val classifier = type.classifier ?: return null
    if (classifier is KTypeParameter) {
        val replacement = arguments[classifier] ?: return null
        val value = replacement.type ?: return KTypeProjection.STAR
        val variance = if (projection.variance == KVariance.INVARIANT) replacement.variance else projection.variance
        val result = if (type.isMarkedNullable && !value.isMarkedNullable)
            projectType(value.classifier ?: return null, value.arguments, true) else value
        return KTypeProjection(variance, result)
    }
    if (type.arguments.isEmpty()) return projection
    val nested = type.arguments.map { substitute(it, arguments) ?: return null }
    return KTypeProjection(projection.variance, projectType(classifier, nested, type.isMarkedNullable))
}
