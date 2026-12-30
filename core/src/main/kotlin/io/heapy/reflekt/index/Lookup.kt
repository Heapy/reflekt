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
    internal val calls: CallableCache by lazy { CallableCache() }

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
        // Non-directory providers publish one immutable catalog, without a name switch.
        fixedNames = !linked || fixed
    }

    private val files = IdentityHashMap<ReflektDirectory, Array<Lazy<CatalogBuilder>?>>()
    // The first entry wins by name. Other loaders can own the same qualified name.
    private val names = ConcurrentHashMap<String, TypeEntry>()
    @Volatile private var shadowed = emptyMap<KClass<*>, TypeEntry>()
    @Volatile private var catalog: Catalog? = null

    // Load in service order even when individual files were requested in a different order.
    // Reusing the entries preserves KParameter identity and the ownership of access grants.
    private fun loadCatalog(): Catalog {
        val source = Entries()
        val result = Catalog(source) {
            for (provider in providers) {
                if (linked && provider is ReflektDirectory) {
                    for (position in 0 until provider.size) {
                        val file = synchronized(this@Lookup) { select(provider, position) }
                        include(Registry.publish(file))
                    }
                } else provider.register(this)
            }
        }
        // A dynamic directory can change its answer between opening a file and discovery.
        // Reconcile outside the monitor because KClass callbacks can publish other entries.
        var restored = 0
        while (true) {
            synchronized(this) {
                val count = names.size + shadowed.size
                if (fixedNames || restored == count) {
                    catalog = result
                    files.clear()
                    names.clear()
                    shadowed = emptyMap()
                    return result
                }
                restored = count
            }
            for ((name, entry) in names) {
                source.names[name] = entry.type
                source.types[entry.type] = entry
            }
            source.types.putAll(shadowed)
        }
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
        return if (type == null || entry.type == type) entry else shadowed[type]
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
        // Discovery can replace both caches while a mirror supplies its name.
        return catalog?.find(name, type)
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
        if (file == null) return all.find(name, type)
        val hit = cached(name, type)
        if (hit != null) return hit
        val snapshot = Registry.publish(file)
        // An adjacent declaration in the same file may be shadowed by a later provider.
        val entry = snapshot.find(name) ?: return null
        val winner = synchronized(this) {
            if (catalog == null) names.putIfAbsent(name, entry) ?: entry else null
        } ?: return all.find(name, type)
        if (type == null || winner.type == type) return winner
        val exact = snapshot.find(type) ?: return null
        if (fixedNames) return exact
        return publishShadowed(type, exact)
    }

    // Only dynamic directories with equal names from different loaders need a second table.
    // Copy before competing for publication so a custom mirror can reenter lookup safely.
    private fun publishShadowed(type: KClass<*>, entry: TypeEntry): TypeEntry? {
        while (true) {
            val before = shadowed
            before[type]?.let { return it }
            val after = before + (entry.type to entry)
            synchronized(this) {
                if (catalog != null) break
                if (shadowed !== before) continue
                shadowed = after
                return entry
            }
        }
        return all.types[type]
    }

    private fun Catalog.find(name: String, type: KClass<*>?): TypeEntry? {
        val owner = type ?: names[name] ?: return null
        return types[owner]
    }
}
