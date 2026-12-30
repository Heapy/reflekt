package boundary

private val steps = mutableListOf<String>()

enum class KeyRead { NOW; init { steps += "key" } }
enum class ValueRead { NOW; init { steps += "value" } }
enum class ItemRead { NOW; init { steps += "item" } }
enum class SpareRead { NOW; init { steps += "spare" } }
annotation class KeyMark(val value: KeyRead = KeyRead.NOW)
annotation class ValueMark(val value: ValueRead = ValueRead.NOW)
annotation class ItemMark(val value: ItemRead = ItemRead.NOW)
annotation class SpareMark(val value: SpareRead = SpareRead.NOW)

@KeyMark class Region(val code: String)
@ValueMark class Price(val cents: Int)
@ItemMark class Product(val name: String)
@SpareMark class Spare(val sku: Long)

class Shelf {
    val items: List<Product> = emptyList()
    val prices: Map<Region, List<Price?>> = emptyMap()
    val spare: Spare? = null
}

fun main() {
    val shelf = Shelf()
    val before = "${shelf.prices.size}:${shelf.items.size}:$steps"
    val table = shelf::prices.getter
    val keys = "${table.parameters.size}:$steps"
    val items = shelf::items.getter
    val listing = "${items.parameters.size}:$steps"
    val value = table.call()
    val repeat = "${value.size}:${items.call().size}:$steps"
    val last = shelf::spare.getter
    val spare = "${last.parameters.size}:$steps"
    println("shelf|$before|$keys|$listing|$repeat|$spare")
}
