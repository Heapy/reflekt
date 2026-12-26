package io.heapy.reflekt.metadata

import io.heapy.reflekt.MetadataBuilder

internal fun <T> List<T>.immutableCopy(): List<T> = when (size) {
    0 -> emptyList()
    1 -> listOf(first())
    else -> buildList(size) { addAll(this@immutableCopy) }
}

/** No references to the mutable registration state escape publication. */
public class ClassMetadata internal constructor(source: MetadataBuilder) {
    val annotations = source.annotations?.immutableCopy()
    val superclasses = source.superclasses?.immutableCopy()
    val allSuperclasses = source.allSuperclasses?.immutableCopy()
    val supertypes = source.supertypes?.immutableCopy()
    val allSupertypes = source.allSupertypes?.immutableCopy()
    val starProjectedType = source.starProjectedType
    val typeParameters = source.typeParameters?.immutableCopy()
    val nestedClasses = source.nestedClasses?.immutableCopy()
    val sealedSubclasses = source.sealedSubclasses?.immutableCopy()
    val companionObject = source.companionObject
    val primaryConstructor = source.primaryConstructor
    val completeness = source.completeness
    internal val functions = source.functions.snapshot()
    internal val setters = source.setters.snapshot()
}

private fun <K, V> Map<K, V>.snapshot(): Map<K, V> =
    if (isEmpty()) emptyMap() else buildMap(size) { putAll(this@snapshot) }
