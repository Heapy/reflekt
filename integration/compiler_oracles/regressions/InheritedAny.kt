package boundary

import kotlin.reflect.KClass

@Target(AnnotationTarget.FUNCTION, AnnotationTarget.VALUE_PARAMETER)
annotation class Mark

interface Entry {
    @Mark override fun equals(@Mark other: Any?): Boolean
    @Mark override fun hashCode(): Int
    @Mark override fun toString(): String
    @Mark fun match(@Mark other: Any?): Boolean
}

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
