package io.heapy.reflekt

import io.heapy.reflekt.access.*
import io.heapy.reflekt.invocation.IndexedInvoker
import io.heapy.reflekt.platform.fallback
import io.heapy.reflekt.resolution.lookup
import java.lang.ref.ReferenceQueue
import java.lang.ref.WeakReference
import kotlin.reflect.*

private fun KCallable<*>.accessGrant(): AccessGrant? {
    val target = (this as? KProperty.Accessor<*>)?.property ?: this
    target.grant()?.let { return it }
    val resolved = target as? IndexedInvoker ?: target.lookup() ?: return null
    return publicGrant(target, declarationOf(resolved)?.flags?.bits ?: 0)
}

public fun indexedAccessible(reference: KCallable<*>): Boolean =
    reference.accessGrant()?.get(reference) ?: fallback.accessible(reference)

public fun setIndexedAccessible(reference: KCallable<*>, value: Boolean) {
    val grant = reference.accessGrant()
    if (grant == null) fallback.setAccessible(reference, value) else grant[reference] = value
}

// Public flags never authorize a restricted call or retain a bound receiver.
private val queue = ReferenceQueue<KCallable<*>>()
private val grants = HashMap<AccessKey, AccessGrant>()

private class AccessKey(target: KCallable<*>) :
    WeakReference<KCallable<*>>(target, queue) {
    private val hash = System.identityHashCode(target)
    override fun hashCode() = hash
    override fun equals(other: Any?) = this === other ||
        (other is AccessKey && get()?.let { it === other.get() } == true)
}

@Synchronized internal fun publicGrant(target: KCallable<*>, modifiers: Int): AccessGrant {
    while (true) grants.remove(queue.poll() ?: break)
    return grants.getOrPut(AccessKey(target)) { AccessGrant(modifiers = modifiers) }
}
