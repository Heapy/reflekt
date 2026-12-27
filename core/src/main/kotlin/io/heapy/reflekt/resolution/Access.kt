package io.heapy.reflekt.resolution

import io.heapy.reflekt.access.*
import io.heapy.reflekt.invocation.IndexedInvoker
import java.lang.ref.ReferenceQueue
import java.lang.ref.WeakReference
import kotlin.reflect.*

private fun KCallable<*>.accessGrant(): AccessGrant? {
    val target = (this as? KProperty.Accessor<*>)?.property ?: this
    val grant = target.grant()
    if (grant != null) return grant
    val resolved = target as? IndexedInvoker ?: target.lookup() ?: return null
    return publicGrant(target, declarationOf(resolved)?.flags?.bits ?: 0)
}

public fun indexedAccessible(reference: KCallable<*>): Boolean =
    reference.accessGrant()?.get(reference) ?: callableFallback(reference).accessible(reference)

public fun setIndexedAccessible(reference: KCallable<*>, value: Boolean) {
    val grant = reference.accessGrant()
    if (grant == null) callableFallback(reference).setAccessible(reference, value) else grant[reference] = value
}

// Public flags never authorize a restricted call or retain a bound receiver.
private val queue = ReferenceQueue<KCallable<*>>()
private val grants = HashMap<AccessKey, AccessGrant>()

private class AccessKey(target: KCallable<*>) :
    WeakReference<KCallable<*>>(target, queue) {
    private val hash = System.identityHashCode(target)
    override fun hashCode() = hash
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is AccessKey) return false
        val target = get() ?: return false
        return target === other.get()
    }
}

@Synchronized internal fun publicGrant(target: KCallable<*>, modifiers: Int): AccessGrant {
    while (true) grants.remove(queue.poll() ?: break)
    val key = AccessKey(target)
    val existing = grants[key]
    if (existing != null) return existing
    val grant = AccessGrant(inherited = null, modifiers = modifiers)
    grants[key] = grant
    return grant
}
