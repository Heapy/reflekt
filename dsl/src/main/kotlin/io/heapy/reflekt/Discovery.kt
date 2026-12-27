package io.heapy.reflekt

import io.heapy.reflekt.index.*
import java.util.Collections
import kotlin.reflect.KClass

/** Only DSL discovery needs reverse indexes. Their lifetime follows the provider's defining loader. */
private object Tables : ClassCache<Discovery>() {
    override fun compute(type: Class<*>) = Discovery(indexedCatalog(type))
}

internal val discovery: Discovery
    get() {
        val scope = lookup
        // A context loader with only parent providers has no safe class to own its tables.
        return scope.discoveryAnchor?.let { Tables[it] } ?: Discovery(scope.all)
    }

internal class Discovery(private val catalog: Catalog) {
    val packages by lazy { catalog.types.keys.groupBy { it.java.packageName }.freeze() }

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
