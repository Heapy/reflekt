package io.heapy.reflekt

import kotlin.reflect.*
import io.heapy.reflekt.types.resolveSubtype
import io.heapy.reflekt.platform.fallback

fun indexedIsSupertypeOf(type: KType, other: KType) = indexedIsSubtypeOf(other, type)

fun indexedIsSubtypeOf(type: KType, other: KType): Boolean =
    resolveSubtype(type, other) ?: fallback.isSubtype(type, other)
