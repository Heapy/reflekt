package reader

import boundary.Columns
import boundary.Custom
import boundary.Preset

@Columns
class Copied

private fun Columns.axes() = value.flatMap { it.keys.map { key -> key.type.java.name } }

fun main() {
    val inherited = Preset::class.annotations.filterIsInstance<Columns>().single()
    val copied = Copied::class.annotations.filterIsInstance<Columns>().single()
    val custom = Custom::class.annotations.filterIsInstance<Columns>().single()
    println("columns.axes|" + inherited.axes() + "|" + copied.axes() + "|" + custom.axes())
}
