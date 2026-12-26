package io.heapy.reflekt

import kotlin.reflect.*
import io.heapy.reflekt.types.resolveSubtype
import io.heapy.reflekt.platform.fallback

public fun indexedIsSupertypeOf(type: KType, other: KType): Boolean = indexedIsSubtypeOf(other, type)

public fun indexedIsSubtypeOf(type: KType, other: KType): Boolean =
    resolveSubtype(type, other) ?: fallback.isSubtype(type, other)
