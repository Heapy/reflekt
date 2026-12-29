package shared

open class KotlinArrays<T> {
    fun source(values: Array<out T>) = values
    fun sink(values: Array<in T>) = values
}
