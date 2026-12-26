package io.heapy.reflekt.types

import io.heapy.reflekt.indexedEntry
import io.heapy.reflekt.metadata.ClassMetadata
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

/** The installed parent's index owns its edges, including any changed generic arguments.
 * The compiled closure is only authoritative on branches with no provider (e.g. the JDK).
 */
internal fun expandParents(direct: List<KType>?, compiled: List<KType>?): List<KType>? {
    if (direct == null || direct.singleOrNull()?.classifier == Any::class) return direct ?: compiled
    val result = linkedSetOf<KType>()
    for (edge in direct) {
        if (!result.add(edge)) continue
        val owner = edge.classifier as? KClass<*> ?: return null
        if (owner == Any::class) continue
        val parent = indexedEntry(owner)?.details
        val inherited = if (parent == null) {
            compiled?.filter { (it.classifier as KClass<*>).java.isAssignableFrom(owner.java) }
        } else parent.projectParents(edge)
        result.addAll(inherited ?: return null)
    }
    return java.util.Collections.unmodifiableList(ArrayList(result))
}

private fun ClassMetadata.projectParents(edge: KType): List<KType>? {
    val inherited = allSupertypes ?: return null
    if (edge.arguments.isEmpty()) return inherited
    val parameters = typeParameters ?: return null
    if (parameters.size != edge.arguments.size) return null
    val bindings = parameters.zip(edge.arguments).toMap()
    return inherited.map { substitute(KTypeProjection.invariant(it), bindings)?.type ?: return null }
}
