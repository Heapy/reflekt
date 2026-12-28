package boundary

import external.Layout
import kotlin.reflect.KClass

@Layout
class Display

@Layout(axes = [Array<Array<IntArray>>::class])
class Override

private fun axis(values: Array<KClass<*>>) = values.joinToString("/") { it.java.name }

private fun details(type: KClass<*>): String {
    val layout = type.annotations.filterIsInstance<Layout>().single()
    val detached = layout.axes
    detached[0] = String::class
    val rows = layout.table.rows.map { axis(it.types) }
    return "${axis(layout.axes)}:${layout.table.type.java.name}:$rows"
}

fun main() {
    val explicit = Override::class.annotations.filterIsInstance<Layout>().single()
    println("binary.arrays|${details(Display::class)}|${axis(explicit.axes)}")
}
