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
    val again = "${Shelf()::capacity.getter.parameters.size}:$events"
    val bins = Bin()::number
    val crates = Crate()::units
    val amounts = "${bins.get()}:${crates.get()}:$events"
    val standard = "${bins.getter.parameters.size}:$events"
    val indirect = "${crates.getter.parameters.size}:$events"
    println("stock|$cold|$inherited|$direct|$again|$amounts|$standard|$indirect")
}

enum class Shape { BOX; init { events += "shape" } }
enum class Grade { NEW; init { events += "grade" } }
annotation class Shaped(val code: Shape = Shape.BOX)
annotation class Graded(val code: Grade = Grade.NEW)
@Shaped class Box
@Graded class Product

class Bin : Comparable<Box> {
    val number = 4
    override fun compareTo(other: Box) = 0
}

open class Supply : Rack<Product>()
class Crate : Supply() {
    val units = 5
}
