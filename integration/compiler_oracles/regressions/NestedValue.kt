package boundary

import kotlin.reflect.KClass

@JvmInline value class Count(val n: Int)
@JvmInline value class Units(val count: Count)
@JvmInline value class Pending(val count: Count?)

open class Rack<T> {
    fun place(item: T, zone: String = "default"): String = "$zone:$item"
}

class Single : Rack<Count>()
class Stock : Rack<Units>()
class Reserve : Rack<Units?>()
class Orders : Rack<Pending?>()

private fun read(owner: KClass<*>, rack: Any, wrapped: Any): String {
    val place = owner.members.single { it.name == "place" }
    val (target, item, zone) = place.parameters
    return listOf(wrapped, null).joinToString(",") { value ->
        val args = mapOf(item to value, target to rack)
        val direct = place.call(rack, value, "east")
        val supplied = place.callBy(args + (zone to "north"))
        val omitted = place.callBy(args)
        "$direct/$supplied/$omitted"
    }
}

fun main() {
    val count = Count(5)
    println(listOf(
        read(Single::class, Single(), count),
        read(Stock::class, Stock(), Units(count)),
        read(Reserve::class, Reserve(), Units(count)),
        read(Orders::class, Orders(), Pending(null)),
    ).joinToString("|"))
}
