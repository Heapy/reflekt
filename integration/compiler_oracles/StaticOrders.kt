package boundary

import kotlin.reflect.KFunction
import kotlin.reflect.KParameter

private val events = mutableListOf<String>()

enum class Price { SALE; init { events += "sale" } }
enum class Coupon { VALID; init { events += "coupon" } }
enum class Shipping { LOCAL; init { events += "ship" } }

annotation class Offer(val price: Price)
annotation class Apply(val coupon: Coupon)
annotation class Area(val shipping: Shipping)

@JvmInline value class Discount(val cents: Int)

object Cart {
    @JvmStatic @Offer(Price.SALE)
    fun item(name: String) = name.also { events += "item" }
}

object Orders {
    @JvmStatic @Apply(Coupon.VALID)
    fun quote(name: String, saving: Discount? = null) = "$name/${saving?.cents}".also { events += "quote" }
}

object Depot {
    @JvmStatic @Area(Shipping.LOCAL)
    fun reserve(name: String, saving: Discount = Discount(2), days: Int = 3) =
        "$name/${saving.cents}/$days".also { events += "reserve" }
}

private class Order(private val sku: KParameter) : Map<KParameter, String> by mapOf(sku to "pen") {
    override fun containsKey(key: KParameter): Boolean = (key == sku).also { events += "has" }
    override fun get(key: KParameter): String? {
        events += "get"
        return if (key == sku) "pen" else null
    }
}

private fun submit(method: KFunction<String>): String {
    val slots = method.parameters
    val before = events.toList()
    val result = method.callBy(Order(slots.first()))
    val trace = events.toList()
    events.clear()
    return "$before:$result:$trace"
}

class Receipt(val total: Discount) {
    companion object { init { events += "load" } }
    init { events += "receipt" }
}

private fun receipt(): String {
    val create = Receipt::class.constructors.single()
    val before = events.toList()
    val outcome = try {
        create.call(7)
        "accepted"
    } catch (_: IllegalArgumentException) {
        "rejected"
    }
    val rejected = events.toList()
    val total = create.call(Discount(7)).total.cents
    return "$before:$outcome:$rejected:$total:$events"
}

fun main() {
    val item = submit(Cart::item)
    val quote = submit(Orders::quote)
    val next = submit(Depot::reserve)
    val sale = receipt()
    println("orders|$item|$quote|$next|$sale")
}
