package boundary

import external.Column
import external.Phase
import external.Sheet
import external.initialized

@Sheet(columns = [])
class Draft

@Sheet
class Stock

@Sheet(columns = [Column("ids", [Array::class], [])], labels = ["id"])
class Selected

fun main() {
    val before = initialized.toList()
    val empty = Draft::class.annotations.filterIsInstance<Sheet>().single()
    val after = initialized.toList()
    val sheet = Stock::class.annotations.filterIsInstance<Sheet>().single()
    val selected = Selected::class.annotations.filterIsInstance<Sheet>().single()
    val assigned = selected.columns
    val copy = sheet.columns
    if (copy.isNotEmpty() && assigned.isNotEmpty()) copy[0] = assigned.first()
    val phases = copy.lastOrNull()?.phases
    if (phases != null && phases.isNotEmpty()) phases[0] = Phase.INITIAL
    val columns = sheet.columns.map { field ->
        "${field.name}:${field.axes.map { it.java.name }}:${field.phases.toList()}"
    }
    // A broken reader can substitute the entire default array. Observe its contents and cardinality.
    val supplied = assigned.map { field ->
        val axes = field.axes.map { "${it == sheet.identity}:${it.java.name}" }
        "${field.name}:$axes:${field.phases.toList()}"
    }
    println("binary.layout|$before:$after|${empty.columns.size}|$columns|${sheet.labels.toList()}|" +
        "${selected.labels.toList()}:$supplied")
}
