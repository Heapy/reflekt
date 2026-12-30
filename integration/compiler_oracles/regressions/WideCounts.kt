package boundary

import kotlin.reflect.KClass

@JvmInline value class Count(val value: Int)

private val events = StringBuilder()

open class Bin<T> {
    fun total(
        item: T,
        copy: T = item.also { events.append('a') },
        code: String = "row".also { events.append('b') },
        size: Int = code.length.also { events.append('c') },
        zone: Int = (size + 1).also { events.append('d') },
    ): String {
        events.append('e')
        return "$item+$copy:$code:$size:$zone"
    }
}

class Stock : Bin<Count>()
class Orders : Bin<Count?>()

private fun read(owner: KClass<*>, receiver: Any): String {
    val total = owner.members.single { it.name == "total" }
    val params = total.parameters.associateBy { it.name }
    val args = mapOf(params.getValue(null) to receiver, params.getValue("item") to Count(5))
    val both = args + (params.getValue("copy") to Count(7))
    events.clear()
    val named = total.callBy(both + (params.getValue("size") to 8))
    val derived = total.callBy(args + (params.getValue("code") to "AC"))
    val omitted = total.callBy(args)
    return "$named/$derived/$omitted:$events"
}

fun main() {
    val first = read(Stock::class, Stock())
    val second = read(Orders::class, Orders())
    println("wide|$first|$second")
}
