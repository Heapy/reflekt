package io.heapy.reflekt.index

import java.lang.ref.WeakReference
import java.util.WeakHashMap

/** Cache per declaring class. Values may refer back to the class, so weak keys alone are insufficient. */
public abstract class ClassCache<T> {
    protected abstract fun compute(type: Class<*>): T

    // Isolate the superclass reference. Android only provides ClassValue from API 34.
    private class Values<T>(private val source: ClassCache<T>) : ClassValue<T>() {
        override fun computeValue(type: Class<*>) = source.compute(type)
    }

    private val values = try { Values(this) } catch (_: NoClassDefFoundError) { null }
    private val weak = if (values == null) WeakHashMap<Class<*>, WeakReference<T>>() else null

    public operator fun get(type: Class<*>): T = if (values != null) values.get(type) else loadWeak(type)

    private fun loadWeak(type: Class<*>): T {
        val table = requireNotNull(weak)
        synchronized(table) { table[type]?.get()?.let { return it } }
        // Providers may load other classes. Never run their constructors under the map lock.
        val result = compute(type)
        return synchronized(table) {
            table[type]?.get() ?: result.also { if (it != null) table[type] = WeakReference(it) }
        }
    }
}
