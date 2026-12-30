package boundary

import kotlin.reflect.KClass

private fun read(values: List<Annotation>): List<String> = values.map {
    when (it) {
        is Start -> "start=" + it.ticks.contentEquals(IntArray(540) { i -> i })
        is Axis -> "scale=" + it.scale.name
        is End -> "end=" + it.ticks.contentEquals(IntArray(540) { i -> 540 + i })
        else -> "unknown"
    }
}.sorted()

private fun labels(type: KClass<*>) = read(type.annotations)

fun main() {
    val before = events.toList()
    val indexed = labels(Chart::class)
    val initialized = events.toList()
    val literal = read(Chart::class.annotations)
    println("chart|$before|$indexed|$initialized|$literal|$events")
}
