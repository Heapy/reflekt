package io.heapy.reflekt.access

import java.lang.ref.ReferenceQueue
import java.lang.ref.WeakReference
import kotlin.reflect.KCallable

/** Mirrors a public handle's isAccessible flag. It never authorizes invocation of a restricted member. */
internal class PublicAccess {
    private val queue = ReferenceQueue<KCallable<*>>()
    private val enabled = HashSet<Key>()

    private class Key(target: KCallable<*>, queue: ReferenceQueue<KCallable<*>>? = null) :
        WeakReference<KCallable<*>>(target, queue) {
        private val hash = System.identityHashCode(target)
        override fun hashCode() = hash
        override fun equals(other: Any?) = this === other ||
            (other is Key && get()?.let { it === other.get() } == true)
    }

    private fun drain() {
        while (true) enabled.remove(queue.poll() ?: return)
    }

    @Synchronized operator fun get(target: KCallable<*>): Boolean {
        drain()
        return enabled.isNotEmpty() && Key(target) in enabled
    }

    @Synchronized operator fun set(target: KCallable<*>, value: Boolean) {
        drain()
        if (value) enabled.add(Key(target, queue)) else enabled.remove(Key(target))
    }
}
