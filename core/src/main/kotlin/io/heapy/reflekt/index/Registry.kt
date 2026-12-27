package io.heapy.reflekt.index

import io.heapy.reflekt.contract.IndexFormat
import io.heapy.reflekt.platform.PlatformFallback
import java.lang.ref.WeakReference
import java.util.IdentityHashMap
import java.util.ServiceLoader
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

internal class Registry private constructor(val loader: ClassLoader) {
    private val indexes = lazy(LazyThreadSafetyMode.PUBLICATION) {
        val fixed = if (this === primary) begin() else null
        if (fixed != null) Lookup(fixed) else {
            loader.getResource(IndexFormat.LEGACY_SERVICE)?.let { throw IndexFormat.legacy(it.toString()) }
            val providers = ServiceLoader.load(ReflektIndex::class.java, loader).toList()
            val result = Lookup(providers)
            // Discovery has no queried type to own the registry. Never attach it to a parent provider.
            if (this !== primary) {
                for (provider in providers) {
                    if (provider.javaClass.classLoader !== loader) continue
                    Owners.get(provider.javaClass)
                    break
                }
            }
            result
        }
    }
    private val fallbacks = lazy(LazyThreadSafetyMode.PUBLICATION) {
        ServiceLoader.load(PlatformFallback::class.java, loader).firstOrNull()
    }
    val lookup: Lookup get() = publish(indexes)
    val fallback: PlatformFallback? get() = publish(fallbacks)

    companion object {
        private val primary = Registry(ReflektIndex::class.java.classLoader)
        private var started = false
        private var installed: List<ReflektIndex>? = null
        private val children = mutableListOf<WeakReference<Registry>>()

        private val publication = ReentrantLock()
        private val finished = publication.newCondition()
        private val owners = IdentityHashMap<Lazy<*>, Thread>()
        private val waiting = IdentityHashMap<Thread, Lazy<*>>()

        // Serialize only competing requests for the same file or service. Provider callbacks can load others.
        fun <T> publish(target: Lazy<T>): T = if (target.isInitialized()) target.value else initialize(target)

        private fun <T> initialize(target: Lazy<T>): T {
            val current = Thread.currentThread()
            publication.withLock {
                while (target in owners) await(target, current)
                if (target.isInitialized()) return target.value
                owners[target] = current
            }
            try {
                return target.value
            } finally {
                publication.withLock {
                    owners.remove(target)
                    // Catalog waiters must not be woken once for every constituent file.
                    if (waiting.isNotEmpty() && waiting.containsValue(target)) finished.signalAll()
                }
            }
        }

        private fun await(target: Lazy<*>, current: Thread) {
            var owner = owners[target]
            while (owner != null) {
                check(owner !== current) { "Recursive Reflekt initialization" }
                owner = owners[waiting[owner]]
            }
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
        private object Owners : ClassCache<Registry>() {
            override fun compute(type: Class<*>): Registry = child(type.classLoader)
        }

        fun of(type: Class<*>): Registry {
            val loader = type.classLoader
            return if (loader == null || loader === primary.loader) primary else Owners.get(type)
        }

        fun context(): Registry {
            val loader = Thread.currentThread().contextClassLoader
            return if (loader == null || loader === primary.loader) primary else child(loader)
        }

        @Synchronized private fun child(loader: ClassLoader): Registry {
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
            return Registry(loader).also { children += WeakReference(it) }
        }
    }
}
