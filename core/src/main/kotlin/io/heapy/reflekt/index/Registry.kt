package io.heapy.reflekt.index

import io.heapy.reflekt.contract.IndexFormat
import io.heapy.reflekt.platform.PlatformFallback
import java.lang.ref.WeakReference
import java.util.IdentityHashMap
import java.util.ServiceLoader
import java.util.concurrent.locks.Condition
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

internal object Registry {
    internal class Scope(val loader: ClassLoader) {
        private val indexes = lazy(LazyThreadSafetyMode.PUBLICATION) {
            val fixed = if (this === primary) begin() else null
            if (fixed != null) Lookup(fixed) else {
                val legacy = loader.getResource(IndexFormat.LEGACY_SERVICE)
                if (legacy != null) throw IndexFormat.legacy(legacy.toString())
                val providers = ServiceLoader.load(ReflektIndex::class.java, loader).toList()
                // Discovery has no queried type to own the registry or the optional DSL tables.
                val anchor = discoveryAnchor(providers)
                val result = Lookup(providers, anchor)
                if (anchor != null && this !== primary) Owners.get(anchor)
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

        private var provider: PlatformFallback? = null
        // Publish even an absent provider, but let a failed service lookup retry.
        @Volatile private var discovered = false
        val fallback: PlatformFallback? get() = if (discovered) provider else serialize(this) {
            if (!discovered) {
                provider = ServiceLoader.load(PlatformFallback::class.java, loader).firstOrNull()
                discovered = true
            }
            provider
        }
    }

    private val primary = Scope(ReflektIndex::class.java.classLoader)
    // A child lookup may run inside the host's provider discovery. Never start discovery for a cache probe.
    val publishedPrimary: Lookup? get() = primary.publishedLookup
    val hasFixedNames: Boolean get() = primary.lookup.fixedNames
    private var started = false
    private var installed: List<ReflektIndex>? = null
    private val children = mutableListOf<WeakReference<Scope>>()

    private val publication = ReentrantLock()
    private lateinit var finished: Condition
    private val owners = IdentityHashMap<Any, Thread>()
    private val waiting = IdentityHashMap<Thread, Any>()

    // Serialize only competing requests for the same file or service. Provider callbacks can load others.
    fun <T> publish(target: Lazy<T>): T = if (target.isInitialized()) target.value else serialize(target) { target.value }

    // The operation must recheck the published value after a wait. Never execute provider code under the lock.
    fun <T> serialize(target: Any, operation: () -> T): T {
        val current = Thread.currentThread()
        publication.withLock {
            while (target in owners) await(target, current)
            owners[target] = current
        }
        try {
            return operation()
        } finally {
            publication.withLock {
                owners.remove(target)
                // Catalog waiters must not be woken once for every constituent file.
                if (waiting.isNotEmpty() && waiting.containsValue(target)) finished.signalAll()
            }
        }
    }

    private fun await(target: Any, current: Thread) {
        var owner = owners[target]
        while (owner != null) {
            check(owner !== current) { "Recursive Reflekt initialization" }
            owner = owners[waiting[owner]]
        }
        if (!::finished.isInitialized) finished = publication.newCondition()
        waiting[current] = target
        try {
            // Metadata lookup has no cancellation contract. Preserve the caller's interruption status.
            finished.awaitUninterruptibly()
        } finally {
            waiting.remove(current)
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
    private object Owners : ClassCache<Scope>() {
        override fun compute(type: Class<*>): Scope = child(type.classLoader)
    }

    fun of(type: Class<*>): Scope {
        val loader = type.classLoader
        // A parentless loader cannot be a child of the runtime's defining loader.
        return if (loader == null || loader === primary.loader || loader.parent == null) primary else Owners.get(type)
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
