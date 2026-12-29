@file:Suppress("REDUNDANT_PROJECTION")

package frozen

import kotlin.reflect.*
import shared.ProjectionParent

open class ProjectionChild : ProjectionParent<String>()
class ProjectionRelay : ProjectionChild()
class ProjectionReplacement : ProjectionParent<List<out String>>()

open class PlainProjection {
    fun <T : Comparable<in T>> limit(input: List<out T>) = input
}
class PlainProjectionChild : PlainProjection()

private fun KType.projections(): String = this.arguments.joinToString("") {
    val symbol = when (it.variance) {
        KVariance.INVARIANT -> "="
        KVariance.IN -> "-"
        KVariance.OUT -> "+"
        null -> "*"
    }
    symbol + (it.type?.projections() ?: "")
}

private fun row(owner: KClass<*>): String {
    val methods = owner.members.associateBy { it.name }
    val names = if (owner == PlainProjectionChild::class) emptyList() else
        listOf("edited", "platform", "mutable", "nested", "lower", "custom", "arrays", "echo")
    val bound = methods.getValue("limit").typeParameters.single().upperBounds.single().projections()
    return (names + "limit").joinToString(",") {
        val method = methods.getValue(it)
        val input = method.parameters.last().type.projections()
        val result = method.returnType.projections()
        if (input == result) input else "$input/$result"
    } + ":$bound"
}

fun main() {
    val owners = listOf(ProjectionParent::class, ProjectionChild::class, ProjectionRelay::class,
        ProjectionReplacement::class, PlainProjectionChild::class)
    println("projection.views|" + owners.joinToString("|", transform = ::row))
}
