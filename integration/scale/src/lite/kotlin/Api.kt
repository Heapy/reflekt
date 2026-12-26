package perf

import kotlinx.reflect.lite.jvm.kotlin as asLite

internal fun mirror(type: Class<*>) = type.asLite
