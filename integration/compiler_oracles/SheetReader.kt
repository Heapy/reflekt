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
    val copy = sheet.columns
    copy[0] = selected.columns.single()
    copy.last().phases[0] = Phase.INITIAL
    val columns = sheet.columns.map { field ->
        "${field.name}:${field.axes.map { it.java.name }}:${field.phases.toList()}"
    }
    val raw = selected.columns.single().axes.single()
    println("binary.layout|$before:$after|${empty.columns.size}|$columns|${sheet.labels.toList()}|" +
        "${selected.labels.toList()}:${raw == sheet.identity}:${raw.java.name}")
}
