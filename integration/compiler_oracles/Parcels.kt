package boundary

private val events = mutableListOf<String>()

enum class Packing {
    BOX;
    init { events += "default" }
}

enum class Service {
    EXPRESS;
    init { events += "explicit" }
}

annotation class Plan(val cartons: Array<Packing> = [Packing.BOX])
annotation class Dispatch(val service: Service, val packing: Plan = Plan())

class Order {
    @Dispatch(Service.EXPRESS)
    fun send() = Unit
}

fun main() {
    val send = Order::send
    val before = events.toList()
    val order = send.annotations.filterIsInstance<Dispatch>().single()
    val after = events.toList()
    val again = Order::send.annotations.filterIsInstance<Dispatch>().single()
    println("parcel|$before|$after|${order.service}:${order.packing.cartons.toList()}|${order == again}|$events")
}
