package boundary

import kotlin.reflect.KClass
import kotlin.reflect.full.callSuspendBy

@JvmInline value class Count(val value: Int)

private val events = StringBuilder()

open class Bin<T> {
    suspend fun total(
        item: T,
        copy: T = item.also { events.append('a') },
        code: String = "row".also { events.append('b') },
        size: Int = code.length.also { events.append('c') },
        zone: Int = (size + 1).also { events.append('d') },
    ): String {
        events.append('e')
        return "${item?.hashCode()}+${copy?.hashCode()}:$code:$size:$zone"
    }
}

class Stock : Bin<Count>()
class Orders : Bin<Count?>()

private suspend fun read(owner: KClass<*>, receiver: Any): String {
    val total = owner.members.single { it.name == "total" }
    val params = total.parameters.associateBy { it.name }
    val args = mapOf(params.getValue(null) to receiver, params.getValue("item") to Count(5))
    val both = args + (params.getValue("copy") to Count(7))
    events.clear()
    val named = total.callSuspendBy(both + (params.getValue("size") to 8))
    val derived = total.callSuspendBy(args + (params.getValue("code") to "AC"))
    val omitted = total.callSuspendBy(args)
    val empty = total.callSuspendBy(args + (params.getValue("item") to null))
    return "$named/$derived/$omitted/$empty:$events"
}

suspend fun main() {
    val first = read(Stock::class, Stock())
    val second = read(Orders::class, Orders())
    println("bills|$first|$second")
}
