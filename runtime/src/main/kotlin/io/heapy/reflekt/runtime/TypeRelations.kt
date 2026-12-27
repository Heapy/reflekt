package io.heapy.reflekt.runtime

import io.heapy.reflekt.*
import io.heapy.reflekt.platform.fallback
import io.heapy.reflekt.types.resolveSubtype
import kotlin.reflect.*

public fun indexedIsSupertypeOf(type: KType, other: KType): Boolean = indexedIsSubtypeOf(other, type)

public fun indexedIsSubtypeOf(type: KType, other: KType): Boolean =
    resolveSubtype(type, other) ?: fallback.isSubtype(type, other)
