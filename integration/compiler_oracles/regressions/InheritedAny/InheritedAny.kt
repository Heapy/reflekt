package boundary

import kotlin.reflect.KClass

abstract class Stamp : Entry
abstract class Batch : Stamp()

private fun read(owner: KClass<*>): String = owner.members.sortedBy { it.name }.joinToString(",") {
    val method = it.annotations.count { tag -> tag is Mark }
    val values = it.parameters.sumOf { parameter -> parameter.annotations.count { tag -> tag is Mark } }
    "${it.name}=$method/$values"
}

fun main() {
    println(listOf(Entry::class, Stamp::class, Batch::class).joinToString("|", transform = ::read))
}
