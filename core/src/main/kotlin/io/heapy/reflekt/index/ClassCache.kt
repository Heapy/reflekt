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
    private val loader = javaClass.classLoader
    private var weak: WeakHashMap<Class<*>, WeakReference<T>>? = null

    public operator fun get(type: Class<*>): T {
        val local = values ?: return loadWeak(type)
        // A ClassValue on an ancestor or sibling can outlive this cache and pin its loader.
        var owner = type.classLoader
        while (owner !== loader) owner = owner?.parent ?: return loadWeak(type)
        return local.get(type)
    }

    private fun loadWeak(type: Class<*>): T {
        val table = synchronized(this) {
            weak?.get(type)?.get()?.let { return it }
            weak ?: WeakHashMap<Class<*>, WeakReference<T>>().also { weak = it }
        }
        // Providers may load other classes. Never run their constructors under the map lock.
        val result = compute(type)
        return synchronized(this) {
            table[type]?.get() ?: result.also { if (it != null) table[type] = WeakReference(it) }
        }
    }
}
