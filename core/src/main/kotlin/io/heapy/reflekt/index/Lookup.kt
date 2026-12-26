package io.heapy.reflekt.index

import io.heapy.reflekt.*
import java.util.IdentityHashMap
import java.util.concurrent.ConcurrentHashMap
import kotlin.jvm.internal.ClassBasedDeclarationContainer
import kotlin.reflect.KClass

public class Lookup internal constructor(sources: List<ReflektIndex>) {
    private val providers = sources.toList()
    // Direct construction and class queries never look up a callable by reference.
    internal val calls by lazy { CallableCache() }
    init { providers.forEach(ReflektIndex::validateFormat) }
    private val files = IdentityHashMap<ReflektDirectory, MutableMap<Int, Catalog>>()
    private val names = ConcurrentHashMap<String, TypeEntry>()
    // The stdlib can create a fresh KClass wrapper on every conversion. Its JVM class is canonical.
    private val loaded = ConcurrentHashMap<Class<*>, TypeEntry>()
    private val linked = providers.all { it is ReflektDirectory }

    // Load in service order even when individual files were requested in a different order.
    // Reusing the entries preserves KParameter identity and the ownership of access grants.
    private val complete = lazy(this) {
        val result = Catalog {
            for (provider in providers) {
                val opened = files[provider]
                if (provider is ReflektDirectory && opened != null) {
                    repeat(provider.size) { position ->
                        val file = opened[position]
                        if (file == null) provider.provider(position).apply { validateFormat() }.register(this)
                        else include(file)
                    }
                } else provider.register(this)
            }
        }
        files.clear()
        names.clear()
        loaded.clear()
        result
    }
    public val all: Catalog get() = complete.value

    public fun entry(type: KClass<*>): TypeEntry? {
        if (!linked || complete.isInitialized()) return all.types[type]
        if (type is ClassBasedDeclarationContainer) loaded[type.jClass]?.let { return it }
        val name = type.qualifiedName ?: return null
        return resolve(name)?.takeIf { it.type == type }
    }

    public fun find(name: String): KClass<*>? =
        if (!linked || complete.isInitialized()) all.names[name] else resolve(name)?.type

    // The string switch is pure. A miss must never acquire the global publication lock
    // or retain an arbitrary class (and its class loader) as a negative cache key.
    private fun resolve(name: String): TypeEntry? {
        names[name]?.let { return it }
        for (index in providers.indices.reversed()) {
            val directory = providers[index] as ReflektDirectory
            val position = directory.file(name)
            if (position >= 0) return open(directory, position, name)
        }
        return null
    }

    @Synchronized
    private fun open(directory: ReflektDirectory, position: Int, name: String): TypeEntry? {
        if (complete.isInitialized()) return all.names[name]?.let { all.types[it] }
        names[name]?.let { return it }
        val group = files.getOrPut(directory, ::mutableMapOf)
        val file = group.getOrPut(position) {
            Catalog { directory.provider(position).apply { validateFormat() }.register(this) }
        }
        // An adjacent declaration in the same file may be shadowed by a later provider.
        val type = file.names[name] ?: return null
        val entry = file.types.getValue(type)
        names[name] = entry
        loaded[type.java] = entry
        return entry
    }
}
