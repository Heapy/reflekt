package io.heapy.reflekt.metadata

import io.heapy.reflekt.access.*
import io.heapy.reflekt.*
import io.heapy.reflekt.invocation.GeneratedFunction
import java.util.concurrent.ConcurrentHashMap
import kotlin.reflect.*

internal fun <T> List<T>.immutableCopy(): List<T> = when (size) {
    0 -> emptyList()
    1 -> listOf(first())
    else -> buildList(size) { addAll(this@immutableCopy) }
}

/** No references to the mutable registration state escape publication. */
internal class ClassMetadata(source: MetadataBuilder) {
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
    val functions = source.functions.snapshot()
    val setters = source.setters.snapshot()
    val singleConstructor = if (completeness.constructors)
        functions.values.singleOrNull { it.flags.isConstructor }?.takeIf { it.visibility == KVisibility.PUBLIC }
    else null

    val publicLists = ConcurrentHashMap<ClassOperation, List<KCallable<*>>>(2)
    val byName by lazy {
        if (!completeness.members) emptyMap()
        else uniqueNames(functions.values, { it.name }) { fn ->
            if (fn.flags.isConstructor || hasAccessGrant(expose(fn.reference))) null else fn
        }
    }
}

private fun <K, V> Map<K, V>.snapshot(): Map<K, V> =
    if (isEmpty()) emptyMap() else buildMap(size) { putAll(this@snapshot) }
