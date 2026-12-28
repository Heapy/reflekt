package io.heapy.reflekt.lite

import io.heapy.reflekt.index.ClassCache
import io.heapy.reflekt.index.Lookup
import io.heapy.reflekt.index.indexedLookup
import java.lang.ref.WeakReference
import java.util.Collections
import java.util.WeakHashMap
import kotlin.reflect.KDeclarationContainer
import kotlin.reflect.KFunction

private typealias FacadeTable = Map<KDeclarationContainer?, List<KFunction<*>>>

private fun Lookup.facades(): FacadeTable {
    val groups = mutableMapOf<KDeclarationContainer?, MutableList<KFunction<*>>>()
    for (entry in all.functions) {
        if (entry.completeFacade) groups.getOrPut(entry.facade, ::mutableListOf).add(entry.function)
    }
    return Collections.unmodifiableMap(groups.mapValues { Collections.unmodifiableList(it.value) })
}

private object Facades : ClassCache<FacadeTable>() {
    override fun compute(type: Class<*>) = indexedLookup(type).facades()
}

// A loader with only inherited providers has no local provider class to own its table.
// Both keys and values are weak because a function can retain the lookup via its loader.
private object Inherited {
    private val tables = WeakHashMap<Lookup, WeakReference<FacadeTable>>()

    operator fun get(scope: Lookup): FacadeTable {
        synchronized(tables) { tables[scope]?.get()?.let { return it } }
        // Loading providers can re-enter lookup. Never do this while holding the map lock.
        val candidate = scope.facades()
        synchronized(tables) {
            tables[scope]?.get()?.let { return it }
            tables[scope] = WeakReference(candidate)
            return candidate
        }
    }
}

internal val Lookup.completeFacades: FacadeTable
    get() = discoveryAnchor?.let { Facades[it] } ?: Inherited[this]
