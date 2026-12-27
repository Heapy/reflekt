package io.heapy.reflekt.index

import java.lang.ref.WeakReference
import java.util.WeakHashMap

/** Cache per declaring class. Values may refer back to the class, so weak keys alone are insufficient. */
public abstract class ClassCache<T> {
    protected abstract fun compute(type: Class<*>): T

    // Isolate the superclass reference. Android only provides ClassValue from API 34.
    private inner class Values : ClassValue<T>() {
        private val loader = this@ClassCache.javaClass.classLoader

        // Parent and sibling classes may outlive this cache. Even a sentinel could pin its loader.
        override fun computeValue(type: Class<*>): T? = if (owns(type)) compute(type) else null

        fun owns(type: Class<*>): Boolean {
            var owner = type.classLoader
            while (owner !== loader) owner = owner?.parent ?: return false
            return true
        }
    }

    private val values = try { Values() } catch (_: NoClassDefFoundError) { null }
    @Volatile private var weak: WeakHashMap<Class<*>, WeakReference<T>>? = null

    public operator fun get(type: Class<*>): T {
        val local = values
        if (local != null) {
            val result = local.get(type)
            // A null computed for an owned class is a cached miss.
            if (result != null || local.owns(type)) return result
        }
        return loadWeak(type)
    }

    private fun loadWeak(type: Class<*>): T {
        weak?.let { table ->
            synchronized(this) { table[type]?.get()?.let { return it } }
        }
        // Providers may load other classes. Never run their constructors under the map lock.
        val result = compute(type)
        // A concurrent computation may have published a value while this one missed.
        if (result == null && weak == null) return result
        return synchronized(this) {
            val table = weak ?: WeakHashMap<Class<*>, WeakReference<T>>().also { weak = it }
            table[type]?.get() ?: result.also { if (it != null) table[type] = WeakReference(it) }
        }
    }
}
