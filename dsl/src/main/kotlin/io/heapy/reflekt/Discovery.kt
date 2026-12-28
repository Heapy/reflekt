package io.heapy.reflekt

import io.heapy.reflekt.index.*
import java.util.Collections
import kotlin.reflect.KClass

/** Only DSL discovery needs reverse indexes. Their lifetime follows the provider's defining loader. */
private object Tables : ClassCache<Discovery>() {
    override fun compute(type: Class<*>) = Discovery(indexedLookup(type).all)
}

internal val discovery: Discovery
    get() {
        val scope = lookup
        // A context loader with only parent providers has no safe class to own its tables.
        return scope.discoveryAnchor?.let { Tables[it] } ?: Discovery(scope.all)
    }

private const val PRIMITIVE_PACKAGE = "java.lang"

// Class.getPackageName() requires Android API 31. Nested types keep '$' in their binary names.
private fun KClass<*>.referenceComponentName(): String? {
    var type: Class<*> = java
    while (type.isArray) type = type.componentType
    return if (type.isPrimitive) null else type.name
}

// Only the reverse index needs a substring. Query predicates can compare the prefix in place.
internal fun KClass<*>.isInPackage(name: String): Boolean {
    val binary = referenceComponentName() ?: return name == PRIMITIVE_PACKAGE
    return binary.lastIndexOf('.').coerceAtLeast(0) == name.length && binary.startsWith(name)
}

internal class Discovery(private val catalog: Catalog) {
    val functions by lazy { Collections.unmodifiableList(catalog.functions.filter { it.signature != null }) }

    val declarations by lazy { Collections.unmodifiableList(catalog.functions.map { it.function }) }

    val packages by lazy {
        catalog.types.keys.groupBy { it.referenceComponentName()?.substringBeforeLast('.', "") ?: PRIMITIVE_PACKAGE }.freeze()
    }

    val annotated by lazy {
        val groups = mutableMapOf<String, MutableList<KClass<*>>>()
        for (entry in catalog.types.values) {
            for (name in entry.annotations.distinct()) groups.getOrPut(name, ::mutableListOf).add(entry.type)
        }
        groups.freeze()
    }

    val subtypes by lazy { Hierarchy(catalog.types.values) }

    // The local builders never escape. Expose read-only views even within the DSL.
    private fun <T> Map<String, List<T>>.freeze(): Map<String, List<T>> =
        Collections.unmodifiableMap(mapValues { Collections.unmodifiableList(it.value) })
}
