package boundary

import external.Channel
import external.Format
import external.State
import external.Transport
import kotlin.reflect.KProperty0

enum class Lot { NEW; init { State.events += "lot" } }
annotation class Tagged(val lot: Lot = Lot.NEW)
@Tagged class Batch
class Carrier : Transport()

class Consignment {
    val items: List<Map<Carrier, Batch>> = emptyList()
    val routes: Map<Format, Channel> = emptyMap()
    fun routes(via: Transport) = via
}

private fun read(property: KProperty0<*>): String {
    val reader = property.getter
    val slots = reader.parameters.size
    val state = State.events.toList()
    val value = reader.call()
    return "$slots:$state:$value:${State.events}"
}

fun main() {
    val box = Consignment()
    val cold = "${box.items.size}:${box.routes.size}:${State.events}"
    val routes = read(box::routes)
    val items = read(box::items)
    val again = read(box::routes)
    println("consignment|$cold|$routes|$items|$again")
}
