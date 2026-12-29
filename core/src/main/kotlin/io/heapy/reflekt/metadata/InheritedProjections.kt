package io.heapy.reflekt.metadata

import kotlin.reflect.*

// Full 2.4 strips redundant projections as it visits a type during substitution.
// A method's own parameters cause another visit after the parent arguments are bound.
internal fun KType.projectMember(
    bindings: Map<KTypeParameter, KTypeProjection>, owner: Map<KTypeParameter, KTypeProjection>?,
    substituteVariance: Boolean, methodParameters: Boolean,
): KType? = when {
    bindings.isEmpty() -> this
    !substituteVariance -> project(bindings, owner)
    methodParameters -> project(bindings, owner)?.withoutRedundantProjections()
    else -> withoutRedundantProjections()?.project(bindings, owner)
}

private fun KType.withoutRedundantProjections(): KType? {
    val source = arguments
    if (source.isEmpty()) return this
    val declaration = classifier as? KClass<*> ?: return this
    var changed: MutableList<KTypeProjection>? = null
    for (index in source.indices) {
        val projection = source[index].normalized(source is MarkedList && source.redundant(index)) ?: return null
        if (projection === source[index]) continue
        if (changed == null) changed = source.toMutableList()
        changed[index] = projection
    }
    return if (changed == null) this else reproject(declaration, changed, isMarkedNullable)
}

private fun KTypeProjection.normalized(redundant: Boolean): KTypeProjection? {
    val original = type ?: return this
    val nested = original.withoutRedundantProjections() ?: return null
    if (redundant) return KTypeProjection.invariant(nested)
    return if (nested === original) this else KTypeProjection(variance, nested)
}
