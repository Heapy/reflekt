package io.heapy.reflekt.index

import io.heapy.reflekt.ReflektIndex
import io.heapy.reflekt.platform.PlatformFallback
import java.lang.ref.WeakReference
import java.util.ServiceLoader

internal class Registry private constructor(val loader: ClassLoader) {
    val lookup: Lookup by lazy {
        val fixed = if (this === primary) begin() else null
        Lookup(fixed ?: ServiceLoader.load(ReflektIndex::class.java, loader).toList())
    }
    val fallback: PlatformFallback? by lazy {
        ServiceLoader.load(PlatformFallback::class.java, loader).firstOrNull()
    }

    companion object {
        private val primary = Registry(ReflektIndex::class.java.classLoader)
        private var started = false
        private var installed: List<ReflektIndex>? = null
        private val children = mutableListOf<WeakReference<Registry>>()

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
        private object Owners : ClassValue<Registry>() {
            override fun computeValue(type: Class<*>): Registry = child(type.classLoader)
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
