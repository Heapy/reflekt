package boundary

import external.*

class Invoice {
    @Carrier(Service.FAST)
    fun send() = Unit
}

class Filling {
    @Crate([])
    fun pack() = Unit
}

fun main() {
    val order = Invoice::send
    val cold = Events.items.toList()
    val rule = order.annotations.filterIsInstance<Carrier>().single()
    val first = Events.items.toList()
    val crate = Filling::pack.annotations.filterIsInstance<Crate>().single()
    val second = Events.items.toList()
    val again = Invoice::send.annotations.filterIsInstance<Carrier>().single()
    val packed = quote(Packed())
    val draft = quote(Pending())
    println("invoice|$cold|$first|$second|${manifest(rule)}:${packing(crate)}|${rule == again}:${Events.items}|$packed|$draft")
}

@JvmInline value class Count(val amount: Int) {
    override fun toString() = amount.toString()
}

class Packed : PriceBook<Count>()
class Pending : PriceBook<Count?>()

private fun quote(receiver: Any): String {
    val quote = receiver::class.members.single { it.name == "quote" }
    val (target, units, copies, label) = quote.parameters
    val direct = quote.call(receiver, Count(3), Count(4), "box")
    val supplied = quote.callBy(mapOf(target to receiver, copies to null, units to Count(5), label to "set"))
    val omitted = quote.callBy(mapOf(units to null, target to receiver))
    return "$direct,$supplied,$omitted"
}
