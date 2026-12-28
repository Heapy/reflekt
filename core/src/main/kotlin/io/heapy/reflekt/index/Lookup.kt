package io.heapy.reflekt.index

import io.heapy.reflekt.metadata.qualifiedIndexName
import java.util.IdentityHashMap
import java.util.concurrent.ConcurrentHashMap
import kotlin.reflect.KClass

public class Lookup internal constructor(
    sources: List<ReflektIndex>,
    /** A class owned by this scope. Child caches must never attach their values to a parent provider. */
    public val discoveryAnchor: Class<*>? = ReflektIndex::class.java,
) {
    private val providers = sources.toList()
    // Direct construction and class queries never look up a callable by reference.
    internal val calls by lazy { CallableCache() }
    init { providers.forEach(ReflektIndex::validateFormat) }
    private val files = IdentityHashMap<ReflektDirectory, Array<Lazy<CatalogBuilder>?>>()
    private val names = ConcurrentHashMap<String, TypeEntry>()
    private val linked = providers.all { it is ReflektDirectory }
    @JvmField internal val fixedNames = providers.all { it is ReflektDirectory && it.hasFixedNames() }
    @Volatile private var catalog: Catalog? = null

    // Load in service order even when individual files were requested in a different order.
    // Reusing the entries preserves KParameter identity and the ownership of access grants.
    private val complete = lazy(LazyThreadSafetyMode.PUBLICATION) {
        val result = Catalog {
            for (provider in providers) {
                if (linked && provider is ReflektDirectory) {
                    repeat(provider.size) { position ->
                        val file = synchronized(this@Lookup) { select(provider, position) }
                        include(Registry.publish(file))
                    }
                } else provider.register(this)
            }
        }
        synchronized(this) {
            catalog = result
            files.clear()
            names.clear()
        }
        result
    }
    public val all: Catalog get() = catalog ?: Registry.publish(complete)

    public fun entry(type: KClass<*>): TypeEntry? {
        if (!linked || catalog != null) return all.types[type]
        val name = type.qualifiedIndexName() ?: return null
        return resolve(name, type)
    }

    public fun find(name: String): KClass<*>? =
        if (!linked || catalog != null) all.names[name] else resolve(name, null)?.type

    // The string switch is pure. A miss must never acquire the global publication lock
    // or retain an arbitrary class (and its class loader) as a negative cache key.
    private fun resolve(name: String, type: KClass<*>?): TypeEntry? {
        names[name]?.let { if (type == null || it.type == type) return it }
        for (index in providers.indices.reversed()) {
            val directory = providers[index] as ReflektDirectory
            val position = directory.file(name)
            if (position < 0) continue
            // An optional declaration may be absent. A parent loader can also have the same name.
            open(directory, position, name, type)?.let { return it }
        }
        return null
    }

    private fun select(directory: ReflektDirectory, position: Int): Lazy<CatalogBuilder> {
        val group = files.getOrPut(directory) { arrayOfNulls(directory.size) }
        return group[position] ?: lazy(LazyThreadSafetyMode.PUBLICATION) {
            val file = CatalogBuilder()
            try {
                directory.provider(position).apply { validateFormat() }.register(file)
            } catch (failure: Throwable) {
                file.close(false)
                throw failure
            }
            file.close(true)
        }.also { group[position] = it }
    }

    private fun open(directory: ReflektDirectory, position: Int, name: String, type: KClass<*>?): TypeEntry? {
        // A KClass implementation can run application code in hashCode or equals.
        val file = synchronized(this) { if (catalog == null) select(directory, position) else null }
        if (file == null) {
            val full = all
            return (type ?: full.names[name])?.let { full.types[it] }
        }
        names[name]?.let { if (type == null || it.type == type) return it }
        val snapshot = Registry.publish(file)
        // An adjacent declaration in the same file may be shadowed by a later provider.
        val entry = snapshot.find(name) ?: return null
        synchronized(this) { if (catalog == null) names.putIfAbsent(name, entry) }
        return if (type == null || entry.type == type) entry else snapshot.find(type)
    }
}
