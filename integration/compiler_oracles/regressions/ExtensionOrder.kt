package boundary

import kotlin.reflect.KCallable
import kotlin.reflect.KClass
import kotlin.reflect.full.declaredMembers

class Toolbar {
    val width = 8
    val String.alignment get() = length
    fun render() = width
    fun String.append() = this + width
}

private fun Collection<KCallable<*>>.names() = map { it.name }
private fun rows(type: KClass<*>) = "${type.members.names()}|${type.declaredMembers.names()}"

fun main() {
    println("order|${rows(Toolbar::class)}|${Toolbar::class.declaredMembers.names()}")
}
