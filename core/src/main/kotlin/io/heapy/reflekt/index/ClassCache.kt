package io.heapy.reflekt.index

import java.lang.ref.WeakReference
import java.util.Collections
import java.util.WeakHashMap

/** Cache per declaring class. Values may refer back to the class, so weak keys alone are insufficient. */
public abstract class ClassCache<T> {
    protected abstract fun compute(type: Class<*>): T
    // Opt in only for immutable lookups whose values cannot retain the runtime's loader.
    internal open fun sharedParent(owner: ClassLoader?): Boolean = false

    // Isolate the superclass reference. Android only provides ClassValue from API 34.
    private inner class Values : ClassValue<T>() {
        private val loader = this@ClassCache.javaClass.classLoader

        // Parent and sibling classes may outlive this cache. Even a sentinel could pin its loader.
        override fun computeValue(type: Class<*>): T? = if (owns(type)) compute(type) else null

        fun owns(type: Class<*>): Boolean {
            var owner = type.classLoader
            if (owner === loader || sharedParent(owner)) return true
            while (owner !== loader) owner = owner?.parent ?: return false
            return true
        }
    }

    private val values = try { Values() } catch (_: NoClassDefFoundError) { null }
    @Volatile private var weak: MutableMap<Class<*>, WeakReference<T>>? = null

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
        // A hit must remain independent of the owner's discovery lock.
        val existing = weak?.get(type)?.get()
        if (existing != null) return existing
        // Providers may load other classes. Never run their constructors under the map lock.
        val result = compute(type)
        if (result == null && weak == null) return result
        return publish(type, result) ?: result
    }

    // Only writers compete for publication. Another computation may have won while this one missed.
    @Synchronized
    private fun publish(type: Class<*>, value: T?): T? {
        var table = weak
        val existing = table?.get(type)?.get()
        if (existing != null || value == null) return existing
        if (table == null) {
            table = Collections.synchronizedMap(WeakHashMap())
            weak = table
        }
        table[type] = WeakReference(value)
        return value
    }
}
