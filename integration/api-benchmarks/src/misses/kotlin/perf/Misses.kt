package perf

// Internal classes in the application loader miss the index but can cache the miss in ClassValue.
internal class Unindexed

// Repeat Class -> KClass inside each operation. Lite falls back during this conversion.
internal fun constructorCount(type: Class<*>) = mirror(type).constructors.size
