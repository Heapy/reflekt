package frozen

import external.ArrayParent
import kotlin.reflect.*

open class DirectArrays : ArrayParent<String>()
class RelayedArrays : DirectArrays()
class ProjectedArrays : ArrayParent<Array<out String>>()

private fun KType.shape(): String {
    val argument = this.arguments.singleOrNull() ?: return ""
    val prefix = when (argument.variance) {
        KVariance.INVARIANT -> "="
        KVariance.IN -> "-"
        KVariance.OUT -> "+"
        null -> "*"
    }
    return prefix + (argument.type?.shape() ?: "")
}

private fun views(receiver: Any): String {
    val byName = receiver::class.members.associateBy { it.name }
    val spread = byName.getValue("spread")
    val values = arrayOf("one", "two")
    val called = spread.call(receiver, values) === values
    val signatures = listOf(
        "fixed", "primitives", "spread", "matrix", "nested", "projected", "source", "sink",
        "consume", "elements", "cursor", "ordered",
    ).map {
        val fn = byName.getValue(it)
        val input = fn.parameters.last().type.shape()
        val output = fn.returnType.shape()
        if (input == output) input else "$input/$output"
    }
    val bound = byName.getValue("bounded").typeParameters.single().upperBounds.single().shape()
    return "${spread.parameters.last().isVararg}:$called:$bound:" + signatures.joinToString(",")
}

@Suppress("REDUNDANT_PROJECTION")
class ComparableArrays : ArrayParent<Comparable<in String>>()

fun arrayViews() = listOf(
    DirectArrays(), RelayedArrays(), ProjectedArrays(), ComparableArrays(),
).joinToString("|", transform = ::views)

fun main() = println("array.views|" + arrayViews())
