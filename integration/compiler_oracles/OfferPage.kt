package boundary

import external.defaultOrder

private val events = mutableListOf<String>()

enum class Price { LOW; init { events += "price" } }
enum class Ribbon { RED; init { events += "ribbon" } }
enum class Wrap { PAPER; init { events += "wrap" } }
enum class Size { SMALL; init { events += "requested" } }

annotation class Offer(
    val requested: Size,
    val price: Price = Price.LOW,
    val ribbon: Array<Ribbon> = [Ribbon.RED],
    val wrap: Wrap = Wrap.PAPER,
)

class Catalog {
    @Offer(requested = Size.SMALL, ribbon = [], wrap = Wrap.PAPER)
    fun order() = Unit
}

fun main() {
    val page = Catalog::order
    val cold = events.toList()
    val offer = page.annotations.filterIsInstance<Offer>().single()
    val first = events.toList()
    val again = Catalog::order.annotations.filterIsInstance<Offer>().single()
    val expected = Offer::class.java.defaultOrder() + "requested"
    val values = "${offer.requested}:${offer.price}:${offer.wrap}:${offer.ribbon.size}"
    println("offer|$cold|${first == expected}|$values|${offer == again}|${events == expected}")
}
