package boundary

private val steps = mutableListOf<String>()

enum class Price { FULL; init { steps += "price" } }
enum class Direction { IN; init { steps += "gate" } }
enum class Floor { FRONT; init { steps += "floor" } }
annotation class Rate(val price: Price = Price.FULL)
annotation class Access(val gate: Direction = Direction.IN)
annotation class Level(val floor: Floor = Floor.FRONT)
@Retention(AnnotationRetention.BINARY) annotation class Published

@Rate class Ticket
@Access interface Pass
@Level open class Section

class Entry @Published constructor(val ticket: Ticket?, val pass: Pass?) {
    init { steps += "entry" }
}

class Audience<T : Section>(val zone: T?) {
    init { steps += "audience" }
}

fun main() {
    val make = ::Entry
    val direct = make.invoke(null, null)
    val raw = "${direct.ticket}:$steps"
    val labels = "${make.annotations.size}:$steps"
    val admission = make.call(null, null)
    val booked = "${admission.pass}:$steps"
    val group = Audience::class.constructors.single().call(null)
    val more = make.call(null, null)
    println("admissions|$raw|$labels|$booked|${group.zone}:${more.ticket}:$steps")
}
