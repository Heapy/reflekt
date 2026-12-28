package perf

// Resolve and cast once. Each measured call uses the Kotlin Function2 interface.
internal class TypedRoute<T : Any>(private val sample: T) {
    private val function = mirror(sample.javaClass).members.single { it.name == "plus" } as (T, Int) -> Int
    val handle get() = function.javaClass.name

    fun invoke(): Int = function(sample, 1)
}
