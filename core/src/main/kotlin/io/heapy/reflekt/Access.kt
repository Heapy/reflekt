package io.heapy.reflekt

import io.heapy.reflekt.access.PublicAccess
import io.heapy.reflekt.access.grant
import io.heapy.reflekt.resolution.isIndexedHandle
import kotlin.reflect.*
import io.heapy.reflekt.platform.fallback

private val publicAccess by lazy { PublicAccess() }

private fun KCallable<*>.accessTarget(): KCallable<*> = if (this is KProperty.Accessor<*>) property else this

public fun indexedAccessible(reference: KCallable<*>): Boolean {
    val target = reference.accessTarget()
    target.grant()?.let { return it.enabled }
    return when {
        target.isIndexedHandle() -> publicAccess[reference]
        else -> fallback.accessible(reference)
    }
}

public fun setIndexedAccessible(reference: KCallable<*>, value: Boolean) {
    val target = reference.accessTarget()
    val grant = target.grant()
    when {
        grant != null -> grant.enabled = value
        target.isIndexedHandle() -> publicAccess[reference] = value
        else -> fallback.setAccessible(reference, value)
    }
}
