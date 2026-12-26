package io.heapy.reflekt.metadata

import io.heapy.reflekt.Completeness
import io.heapy.reflekt.MetadataBuilder
import java.util.Collections
import kotlin.reflect.*

internal fun <T> List<T>.immutableCopy(): List<T> = when (size) {
    0 -> emptyList()
    1 -> listOf(first())
    else -> Collections.unmodifiableList(ArrayList(this))
}

/** No references to the mutable registration state escape publication. */
public class ClassMetadata internal constructor(source: MetadataBuilder) {
    public val annotations: List<Annotation>? = source.annotations?.immutableCopy()
    public val superclasses: List<KClass<*>>? = source.superclasses?.immutableCopy()
    public val allSuperclasses: List<KClass<*>>? = source.allSuperclasses?.immutableCopy()
    public val supertypes: List<KType>? = source.supertypes?.immutableCopy()
    public val allSupertypes: List<KType>? = source.allSupertypes?.immutableCopy()
    public val starProjectedType: KType? = source.starProjectedType
    public val typeParameters: List<KTypeParameter>? = source.typeParameters?.immutableCopy()
    public val nestedClasses: List<KClass<*>>? = source.nestedClasses?.immutableCopy()
    public val sealedSubclasses: List<KClass<*>>? = source.sealedSubclasses?.immutableCopy()
    public val companionObject: KClass<*>? = source.companionObject
    public val primaryConstructor: KFunction<*>? = source.primaryConstructor
    public val completeness: Completeness = source.completeness
    internal val functions = source.functions.snapshot()
    internal val setters = source.setters.snapshot()
}

internal fun <K, V> Map<K, V>.snapshot(): Map<K, V> = when (size) {
    0 -> emptyMap()
    1 -> entries.first().let { Collections.singletonMap(it.key, it.value) }
    else -> Collections.unmodifiableMap(LinkedHashMap(this))
}

internal inline fun <K, V, R> Map<K, V>.snapshot(transform: (V) -> R): Map<K, R> = when (size) {
    0 -> emptyMap()
    1 -> entries.first().let { Collections.singletonMap(it.key, transform(it.value)) }
    else -> Collections.unmodifiableMap(mapValues { transform(it.value) })
}
