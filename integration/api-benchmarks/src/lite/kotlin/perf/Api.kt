package perf

import kotlinx.reflect.lite.jvm.kotlin as asLite

internal typealias Property<T> = kotlinx.reflect.lite.KProperty1<T, Int>
internal fun <T : Any> mirror(type: Class<T>) = type.asLite
