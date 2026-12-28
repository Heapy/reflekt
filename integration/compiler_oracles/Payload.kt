package boundary

import kotlin.reflect.KClass
import kotlin.reflect.full.declaredMemberFunctions

annotation class Series(vararg val values: Int)
annotation class Halves(val left: IntArray, val right: IntArray)

private fun signature(annotations: List<Annotation>): String {
    val sequence = annotations.filterIsInstance<Series>().flatMap { it.values.toList() }
    val halves = annotations.filterIsInstance<Halves>().flatMap { it.left.toList() + it.right.toList() }
    val expected = (0..1024).toList()
    return "${sequence == expected}:${halves == expected}"
}

private fun indexed(type: KClass<*>): String = signature(type.annotations)

fun main() {
    val direct = signature(Chunk::class.annotations)
    val dynamic = indexed(Chunk::class)
    val methods = Chunk::class.declaredMemberFunctions.sortedBy { it.name }
    val rows = methods.map { "${it.name}=${it.call(Chunk())}" }
    val labels = methods.map { signature(it.annotations) }
    println("payload.tables|$direct|$dynamic|$rows|$labels")
}
