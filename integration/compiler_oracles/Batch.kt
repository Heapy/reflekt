package boundary

private val events = mutableListOf<String>()

enum class Arrival { NEW; init { events += "arrival" } }
enum class Shelf { EAST; init { events += "shelf" } }
annotation class Received(val at: Arrival = Arrival.NEW)
annotation class Stored(val where: Shelf)
@Retention(AnnotationRetention.SOURCE) annotation class Preview
@Retention(AnnotationRetention.BINARY) annotation class Shipped

class Batch {
    @field:Received private val zone = 2
    @field:Stored(Shelf.EAST) val aisle = 3
    @get:Preview val estimate get() = zone + aisle
    @get:Shipped val total get() = zone * aisle
}

fun main() {
    val batch = Batch()
    val estimate = batch::estimate
    val total = batch::total
    val cold = "${estimate.get()}:${estimate.getter.annotations.size}:$events"
    val count = total.getter.annotations.size
    val scanned = events.toList()
    val labels = batch::aisle.annotations.size
    val repeat = batch::total.getter.annotations.size
    println("batch|$cold|$count:$scanned|$labels:$repeat:${total.get()}:$events")
}
