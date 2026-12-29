package frozen

import external.ArrayParent
import kotlin.reflect.*

class PlatformText : ArrayParent<String>()
open class PlatformGeneric<T> : ArrayParent<T>()
class PlatformNullable : PlatformGeneric<String?>()
class PlatformNested : ArrayParent<List<String?>?>()

private fun KType.marks(): String {
    val mark = if (this.isMarkedNullable) "?" else "."
    return mark + this.arguments.joinToString("") { it.type?.marks() ?: "*" }
}

private fun platform(receiver: Any): String {
    val members = receiver::class.members.associateBy { it.name }
    val probe = members.getValue("probe")
    val bound = probe.typeParameters.single().upperBounds.single().marks()
    val types = listOf("probe", "matrix", "argument", "source", "bounded", "projected").joinToString(",") {
        val fn = members.getValue(it)
        val inputs = fn.parameters.drop(1).joinToString("") { it.type.marks() }
        inputs + "/" + fn.returnType.marks()
    }
    return "$bound:$types"
}

fun main() {
    val text = PlatformText()
    val marks = listOf(text, PlatformGeneric<String>(), PlatformNullable(), PlatformNested())
        .joinToString("|", transform = ::platform)
    val methods = text::class.members.associateBy { it.name }
    val values = listOf("boxed", "constrained").joinToString(",") {
        val method = methods.getValue(it)
        val nullable = method.call(text, null)
        val integer = method.call(text, 7)
        "$nullable/$integer"
    }
    val widened = methods.getValue("primitive").call(text, 8.toByte())
    val input = methods.getValue("describe").parameters.last().type.arguments.single().variance
    println("platform.types|$marks|$input|$values|$widened")
}
