package sample

// A default forces a generated invoker even when the shared reference fast path is available.
class Tuple(val first: String, val second: String = first) {
    fun eTag() = first
    fun etag() = second
    fun scale(value: Int) = value * 2
}
