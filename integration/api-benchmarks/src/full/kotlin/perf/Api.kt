package perf

internal typealias Mirror = kotlin.reflect.KClass<Sample>
internal typealias Property = kotlin.reflect.KProperty1<Sample, Int>
internal fun mirror(type: Class<Sample>): Mirror = type.kotlin
