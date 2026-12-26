package perf

internal typealias Property<T> = kotlin.reflect.KProperty1<T, Int>
internal fun <T : Any> mirror(type: Class<T>) = type.kotlin
