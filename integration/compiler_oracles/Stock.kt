package boundary

private val events = mutableListOf<String>()

enum class Weight { LIGHT; init { events += "weight" } }
enum class Zone { EAST; init { events += "zone" } }
annotation class Weighed(val value: Weight = Weight.LIGHT)
annotation class Located(val zone: Zone = Zone.EAST)
@Weighed class Package
@Located class Depot

interface Catalog<T>
interface Listings : Catalog<Map<String, List<Array<Package?>>>>
class Shelf : Listings, Comparable<Shelf> {
    val capacity = 7
    override fun compareTo(other: Shelf) = capacity.compareTo(other.capacity)
}

open class Rack<T>
class Store : Rack<Depot>() {
    val count = 3
}

fun main() {
    val slots = Shelf()::capacity
    val items = Store()::count
    val cold = "${slots.get()}:${items.get()}:$events"
    val inherited = "${slots.getter.parameters.size}:$events"
    val direct = "${items.getter.parameters.size}:$events"
    val again = Shelf()::capacity.getter.parameters.size
    println("stock|$cold|$inherited|$direct|$again:$events")
}
