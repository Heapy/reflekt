package frozen

import external.ArrayParent
import kotlin.reflect.KType
import shared.KotlinArrays

class Direct : KotlinArrays<String>()
open class Relay : ArrayParent.Text()
class Through : Relay()

private fun shape(type: KType): String {
    val kind = when (type.classifier) {
        String::class -> "s"
        List::class -> "l"
        else -> "x"
    }
    val item = type.arguments.singleOrNull()?.type
    return kind + (if (type.isMarkedNullable) "?" else "") + (item?.let(::shape) ?: "")
}

private fun read(instance: Any): String {
    val members = instance::class.members.associateBy { it.name }
    val types = listOf("plain", "optional", "wrapped", "labels").map { name ->
        val method = members.getValue(name)
        shape(method.parameters.last().type) + "/" + shape(method.returnType)
    }
    val optional = members.getValue("optional")
    val (target, item) = optional.parameters
    val absent = optional.callBy(mapOf(target to instance, item to null))
    val values = listOf("east", null)
    val forwarded = members.getValue("wrapped").call(instance, values)
    return "$types:$absent:${forwarded === values}"
}

fun main() {
    val signatures = listOf(Direct(), Relay(), Through()).map(::read)
    println("relay|$signatures")
}
