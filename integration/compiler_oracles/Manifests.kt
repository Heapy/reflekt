package boundary

private val events = mutableListOf<String>()

enum class Address { HOME; init { events += "address" } }
enum class Label { FIRST; init { events += "label" } }
annotation class Destination(val address: Address = Address.HOME)
annotation class Tagged(val label: Label = Label.FIRST)

@Destination class Depot
@Tagged class Item

class Shipment(val items: Map<String, List<Item?>>, val count: Int = items.size.also { events += "count" }) {
    init { events += "shipment" }
}

class Transfer(val loads: List<Map<Depot, *>>) {
    init { events += "transfer" }
}

fun main() {
    val ship = ::Shipment
    val slots = ship.parameters
    val cold = "${slots.map { it.isOptional }}:$events"
    try {
        ship.callBy(emptyMap())
        error("missing items accepted")
    } catch (missing: IllegalArgumentException) {
        check("items" in missing.message.orEmpty())
    }
    val rejected = events.toList()
    val parcel = ship.callBy(mapOf(slots.first() to mapOf("parcel" to listOf(null))))
    val delivered = "${parcel.count}:$events"
    val send = ::Transfer
    try {
        send.callBy(emptyMap())
        error("missing loads accepted")
    } catch (missing: IllegalArgumentException) {
        check("loads" in missing.message.orEmpty())
    }
    val retry = events.toList()
    val result = send.callBy(mapOf(send.parameters.single() to emptyList<Map<Depot, *>>()))
    println("manifests|$cold|$rejected|$delivered|$retry|${result.loads.size}:$events")
}
