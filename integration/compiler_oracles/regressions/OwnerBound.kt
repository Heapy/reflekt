package boundary

import kotlin.reflect.KTypeParameter

private var started = false
enum class Region { WEST; init { started = true } }
annotation class Local(val region: Region = Region.WEST)

@Local open class Product

class Catalog<T : Product> {
    fun items(): List<Map<Int, T?>> = emptyList()
}

fun main() {
    val method = Catalog::class.members.single { it.name == "items" }
    val member = started
    val token = method.returnType.arguments.single().type!!.arguments.last().type!!
    val type = started
    val parameter = token.classifier as KTypeParameter
    val classifier = started
    println("$member|$type|$classifier|${parameter.name}")
}
