package shared

open class KotlinArrays<T> {
    fun source(values: Array<out T>) = values
    fun sink(values: Array<in T>) = values
    fun plain(value: T) = value
    fun optional(value: T?) = value
    fun wrapped(value: List<T?>?) = value
    fun labels(value: List<String?>?) = value
    fun <N : Number> quantity(value: N) = value
}
