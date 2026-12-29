package frozen

import external.ArrayParent
import kotlin.reflect.*
import shared.KotlinArrays

class DirectText : KotlinArrays<String>()
class JavaText : ArrayParent.Text()
class JavaNullable : ArrayParent<String?>()
class JavaNested : ArrayParent.Nested<String?>()
class ErasedKotlin : ArrayParent.RawKotlin()
class ErasedRelay : ArrayParent.RawRelay()

private fun KType.render(): String {
    val name = when (val type = this.classifier) {
        is KClass<*> -> type.simpleName
        is KTypeParameter -> type.name
        else -> error("Unknown type $this")
    }
    val nested = this.arguments.singleOrNull()?.type?.let { "<${it.render()}>" }.orEmpty()
    return "$name$nested" + if (this.isMarkedNullable) "?" else ""
}

private fun inspectRelay(receiver: Any): String {
    val members = receiver::class.members.associateBy { it.name }
    val signatures = listOf("plain", "optional", "wrapped", "labels", "quantity").joinToString(",") {
        val method = members.getValue(it)
        val input = method.parameters.last().type.render()
        val output = method.returnType.render()
        if (input == output) input else "$input/$output"
    }
    val optional = members.getValue("optional")
    val (target, value) = optional.parameters
    val named = optional.callBy(mapOf(value to null, target to receiver))
    val number = members.getValue("quantity").call(receiver, 42)
    return "$signatures=$named/$number"
}

fun main() {
    val receivers = listOf(DirectText(), JavaText(), JavaNullable(), JavaNested(), ErasedKotlin(), ErasedRelay())
    println("kotlin.relays|" + receivers.joinToString("|", transform = ::inspectRelay))
}
