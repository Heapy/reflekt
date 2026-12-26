package perf

import kotlinx.reflect.lite.jvm.kotlin as asLite

internal typealias Mirror = kotlinx.reflect.lite.KClass<Sample>
internal typealias Property = kotlinx.reflect.lite.KProperty1<Sample, Int>
internal fun mirror(type: Class<Sample>): Mirror = type.asLite
