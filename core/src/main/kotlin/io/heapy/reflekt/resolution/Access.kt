package io.heapy.reflekt.resolution

import io.heapy.reflekt.access.*
import io.heapy.reflekt.invocation.IndexedInvoker
import kotlin.reflect.*

private fun KCallable<*>.accessGrant(): AccessGrant? {
    val target = (this as? KProperty.Accessor<*>)?.property ?: this
    val grant = target.grant()
    if (grant != null) return grant
    val resolved = target as? IndexedInvoker ?: target.lookup() ?: return null
    return AccessKey.resolve(target, declarationOf(resolved)?.bits ?: 0)
}

public fun indexedAccessible(reference: KCallable<*>): Boolean =
    reference.accessGrant()?.get(reference) ?: callableFallback(reference).accessible(reference)

public fun setIndexedAccessible(reference: KCallable<*>, value: Boolean) {
    val grant = reference.accessGrant()
    if (grant == null) callableFallback(reference).setAccessible(reference, value) else grant[reference] = value
}
