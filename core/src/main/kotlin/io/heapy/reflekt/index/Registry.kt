package io.heapy.reflekt.index

import io.heapy.reflekt.contract.IndexFormat
import io.heapy.reflekt.platform.PlatformFallback
import java.lang.ref.WeakReference
import java.util.ServiceLoader

internal object Registry : ClassCache<Registry.Scope>() {
    // Emit ordinary initializer classes for the cold lookup path. Each invokedynamic site
    // would otherwise bootstrap a new lambda factory before the first constructor call.
    inline fun <T> lazyEntry(crossinline load: () -> T): Lazy<T> =
        lazy(LazyThreadSafetyMode.PUBLICATION, object : () -> T {
            override fun invoke(): T = load()
        })

    internal class Scope(val loader: ClassLoader) {
        private val indexes = lazyEntry {
            val fixed = if (this === primary) begin() else null
            if (fixed != null) Lookup(fixed) else {
                val legacy = loader.getResource(IndexFormat.LEGACY_SERVICE)
                if (legacy != null) throw IndexFormat.legacy(legacy.toString())
                val providers = ServiceLoader.load(ReflektIndex::class.java, loader).toList()
                // Discovery has no queried type to own the registry or the optional DSL tables.
                val anchor = discoveryAnchor(providers)
                val result = Lookup(providers, anchor)
                if (anchor != null && this !== primary) Registry.of(anchor)
                result
            }
        }

        private fun discoveryAnchor(providers: List<ReflektIndex>): Class<*>? {
            if (this === primary) return ReflektIndex::class.java
            for (provider in providers) if (provider.javaClass.classLoader === loader) return provider.javaClass
            return null
        }

        val lookup: Lookup get() = publish(indexes)
        val publishedLookup: Lookup? get() = if (indexes.isInitialized()) indexes.value else null

        // Publish even an absent provider, but let a failed service lookup retry.
        private val services = lazyEntry {
            val service = ServiceLoader.load(PlatformFallback::class.java, loader).firstOrNull()
            // A context lookup can precede every class lookup. An inherited provider outlives this loader.
            if (this !== primary && service != null && service.javaClass.classLoader === loader) {
                Registry.of(service.javaClass)
            }
            service
        }
        val fallback: PlatformFallback? get() = publish(services)
    }

    private val primary = Scope(ReflektIndex::class.java.classLoader)
    // A child lookup may run inside the host's provider discovery. Never start discovery for a cache probe.
    val publishedPrimary: Lookup? get() = primary.publishedLookup
    val hasFixedNames: Boolean get() = primary.lookup.fixedNames
    private var started = false
    private var installed: List<ReflektIndex>? = null
    private val children = mutableListOf<WeakReference<Scope>>()

    // Serialize only competing requests for the same file or service. Provider callbacks can load others.
    fun <T> publish(target: Lazy<T>): T = if (target.isInitialized()) target.value else serialize(target) { target.value }

    // The operation must recheck the published value after a wait. Never execute provider code under the lock.
    fun <T> serialize(target: Any, operation: () -> T): T {
        Publication.claim(target)
        try {
            return operation()
        } finally {
            Publication.release(target)
        }
    }

    // Claim the primary registry before calling application provider constructors outside the lock.
    @Synchronized private fun begin(): List<ReflektIndex>? {
        started = true
        return installed
    }

    @Synchronized fun install(providers: List<ReflektIndex>) {
        check(!started && children.isEmpty() && installed == null) { "Reflekt already initialized" }
        installed = providers
    }

    // A child owns its registry through its classes. The parent must not root the registry
    // through a value that in turn refers to its loader, as a WeakHashMap would.
    override fun compute(type: Class<*>): Scope = type.classLoader?.let { child(it) } ?: primary

    fun of(type: Class<*>): Scope {
        val loader = type.classLoader
        // A parentless loader cannot be a child of the runtime's defining loader.
        return if (loader == null || loader === primary.loader || loader.parent == null) primary else get(type)
    }

    fun context(): Scope {
        val loader = Thread.currentThread().contextClassLoader
        return if (loader == null || loader === primary.loader) primary else child(loader)
    }

    @Synchronized private fun child(loader: ClassLoader): Scope {
        if (installed != null) return primary
        val iterator = children.iterator()
        while (iterator.hasNext()) {
            val registry = iterator.next().get()
            if (registry == null) iterator.remove()
            else if (registry.loader === loader) return registry
        }
        var parent = loader.parent
        while (parent != null && parent !== primary.loader) parent = parent.parent
        if (parent == null) return primary
        val scope = Scope(loader)
        children.add(WeakReference(scope))
        return scope
    }
}
