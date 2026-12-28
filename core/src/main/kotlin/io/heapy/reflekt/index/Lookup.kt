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
    @Volatile private var callCache: CallableCache? = null
    private val cacheLock = Any()
    internal val calls: CallableCache get() = callCache ?: loadCalls()

    private fun loadCalls(): CallableCache = synchronized(cacheLock) {
        callCache ?: CallableCache().also { callCache = it }
    }

    private val linked: Boolean
    @JvmField internal val fixedNames: Boolean

    init {
        var directories = true
        var fixed = true
        for (provider in providers) {
            provider.validateFormat()
            if (provider !is ReflektDirectory) directories = false
            else if (!provider.hasFixedNames()) fixed = false
        }
        linked = directories
        fixedNames = directories && fixed
    }

    private val files = IdentityHashMap<ReflektDirectory, Array<Lazy<CatalogBuilder>?>>()
    private val names = ConcurrentHashMap<String, TypeEntry>()
    @Volatile private var catalog: Catalog? = null

    // Load in service order even when individual files were requested in a different order.
    // Reusing the entries preserves KParameter identity and the ownership of access grants.
    private fun loadCatalog(): Catalog {
        val result = Catalog {
            for (provider in providers) {
                if (linked && provider is ReflektDirectory) {
                    for (position in 0 until provider.size) {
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
        return result
    }

    // This lookup and its individual files own separate publication keys.
    public val all: Catalog get() = catalog ?: Registry.serialize(this) { catalog ?: loadCatalog() }

    public fun entry(type: KClass<*>): TypeEntry? {
        if (!linked || catalog != null) return all.types[type]
        val name = type.qualifiedIndexName() ?: return null
        return resolve(name, type)
    }

    public fun find(name: String): KClass<*>? =
        if (!linked || catalog != null) all.names[name] else resolve(name, null)?.type

    private fun cached(name: String, type: KClass<*>?): TypeEntry? {
        val entry = names[name] ?: return null
        return if (type == null || entry.type == type) entry else null
    }

    // The string switch is pure. A miss must never acquire the global publication lock
    // or retain an arbitrary class (and its class loader) as a negative cache key.
    private fun resolve(name: String, type: KClass<*>?): TypeEntry? {
        val hit = cached(name, type)
        if (hit != null) return hit
        for (index in providers.indices.reversed()) {
            val directory = providers[index] as ReflektDirectory
            val position = directory.file(name)
            if (position < 0) continue
            // An optional declaration may be absent. A parent loader can also have the same name.
            val entry = open(directory, position, name, type)
            if (entry != null) return entry
        }
        return null
    }

    private fun select(directory: ReflektDirectory, position: Int): Lazy<CatalogBuilder> {
        var group = files[directory]
        if (group == null) {
            group = arrayOfNulls(directory.size)
            files[directory] = group
        }
        val existing = group[position]
        if (existing != null) return existing
        val pending = lazy(LazyThreadSafetyMode.PUBLICATION) {
            val file = CatalogBuilder()
            try {
                val provider = directory.provider(position)
                provider.validateFormat()
                provider.register(file)
            } catch (failure: Throwable) {
                file.close(false)
                throw failure
            }
            file.close(true)
        }
        group[position] = pending
        return pending
    }

    private fun open(directory: ReflektDirectory, position: Int, name: String, type: KClass<*>?): TypeEntry? {
        // A KClass implementation can run application code in hashCode or equals.
        val file = synchronized(this) { if (catalog == null) select(directory, position) else null }
        if (file == null) {
            val full = all
            val owner = type ?: full.names[name] ?: return null
            return full.types[owner]
        }
        val hit = cached(name, type)
        if (hit != null) return hit
        val snapshot = Registry.publish(file)
        // An adjacent declaration in the same file may be shadowed by a later provider.
        val entry = snapshot.find(name) ?: return null
        synchronized(this) { if (catalog == null) names.putIfAbsent(name, entry) }
        return if (type == null || entry.type == type) entry else snapshot.find(type)
    }
}
