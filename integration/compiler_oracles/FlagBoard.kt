package boundary

import external.Flags
import external.Trace
import kotlin.reflect.KProperty

abstract class Board : Flags

private fun List<Annotation>.describe() =
    filterIsInstance<Trace>().single().kind.java.typeName.removePrefix("java.lang.")

fun main() {
    val traits = Board::class.members.filterIsInstance<KProperty<*>>()
    val rows = traits.map {
        val getter = it.getter
        val slot = getter.parameters.last()
        val key = slot.type.classifier == Int::class
        val empty = getter.returnType.classifier == Unit::class
        "$key:$empty:${getter.annotations.describe()}:${slot.annotations.describe()}"
    }.sorted()
    println("flags|$rows")
}
