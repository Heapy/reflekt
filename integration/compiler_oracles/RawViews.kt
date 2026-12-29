package frozen

import external.RawParent
import kotlin.reflect.*

open class Legacy : RawParent.Erased()
class LegacyRelay : Legacy()
class ObjectViews : RawParent.Explicit()
class TextViews : RawParent<String>()

private fun KType.shape(): String {
    val name = when (val type = this.classifier) {
        is KClass<*> -> type.simpleName
        is KTypeParameter -> type.name
        else -> error("Unknown type $this")
    }
    val mark = if (this.isMarkedNullable) "?" else ""
    val args = if (this.arguments.isEmpty()) "" else this.arguments.joinToString(",", "<", ">") { projection ->
        val variance = projection.variance?.takeUnless { it == KVariance.INVARIANT }?.let { "$it " }.orEmpty()
        variance + (projection.type?.shape() ?: "*")
    }
    return "$name$mark$args"
}

private fun inspectRaw(receiver: Any): String {
    val methods = receiver::class.members.associateBy { it.name }
    val views = listOf("raw", "token", "table", "stars", "names", "nested", "number").map { name ->
        val method = methods.getValue(name)
        val arg = method.parameters.last().type.shape()
        val result = method.returnType.shape()
        if (arg == result) result else "$arg/$result"
    }
    val number = methods.getValue("number")
    return views.joinToString(";") + "=" + number.call(receiver, 42)
}

fun main() {
    val values = listOf(TextViews(), ObjectViews(), Legacy(), LegacyRelay()).joinToString("|", transform = ::inspectRaw)
    println("raw.views|$values")
}
