package boundary

import kotlin.reflect.KClass

@JvmInline value class Count(val value: Int)
@JvmInline value class Size(val count: Count)
@JvmInline value class Pending(val count: Count?)

private val built = mutableListOf<String>()

class Single(val value: Count?) { init { built += "single:$value" } }
class Required(val value: Size) { init { built += "required:$value" } }
class Stock(val value: Size?) { init { built += "stock:$value" } }
class Order(val value: Pending?) { init { built += "order:$value" } }

private inline fun attempt(create: () -> Any): String {
    built.clear()
    val result = try {
        create()
        "accepted"
    } catch (_: IllegalArgumentException) {
        "rejected"
    }
    return "$result$built"
}

@Suppress("UNCHECKED_CAST")
private fun sample(type: KClass<*>, wrapped: Any): String {
    val factory = type.constructors.single()
    val typed = factory as (Any?) -> Any
    val item = factory.parameters.single()
    return listOf(wrapped, null).joinToString(";") { value ->
        val call = attempt { factory.call(value) }
        val named = attempt { factory.callBy(mapOf(item to value)) }
        val invoke = attempt { typed(value) }
        "$call/$named/$invoke"
    }
}

fun main() {
    val count = Count(5)
    println(sample(Single::class, count))
    println(sample(Required::class, Size(count)))
    println(sample(Stock::class, Size(count)))
    println(sample(Order::class, Pending(count)))
}
