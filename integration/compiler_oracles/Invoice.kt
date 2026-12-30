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
    println("invoice|$cold|$first|$second|${manifest(rule)}:${packing(crate)}|${rule == again}:${Events.items}")
}
