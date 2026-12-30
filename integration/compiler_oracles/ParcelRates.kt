package boundary

private val events = StringBuilder()

@JvmInline
value class Price(val amount: Int) {
    init { events.append('p') }
}

@JvmInline
value class Code(val name: String?) {
    init { events.append('c') }
}

class Parcel(val price: Price, val code: Code, val extra: Price? = Price(price.amount + 1)) {
    companion object { init { events.append('L') } }
    init { events.append('B') }
    fun text() = "${price.amount}/${code.name}/${extra?.amount}"
}

open class Transport<T> {
    fun echo(value: T): T = value.also { events.append('e') }
}
class Freight : Transport<Price>()

private fun failure(run: () -> Any?): String = try {
    run()
    "accepted"
} catch (_: IllegalArgumentException) {
    "rejected"
}

fun main() {
    val factory = Parcel::class.constructors.single()
    val (price, code, extra) = factory.parameters
    val before = events.toString()
    val invalid = failure { factory.call(4, null, null) }
    val rejected = events.toString()
    val zero = factory.call(null, null, null).text()
    val boxed = factory.callBy(mapOf(extra to Price(3), code to Code(null), price to Price(8))).text()
    val omitted = factory.callBy(mapOf(code to Code("a"), price to null)).text()
    val method = Freight::class.members.single { it.name == "echo" }
    val (owner, item) = method.parameters
    val receiver = Freight()
    val direct = method.call(receiver, null)
    val named = method.callBy(mapOf(item to Price(9), owner to receiver))
    val raw = failure { method.call(receiver, 6) }
    println("parcel|[$before]|$invalid:[$rejected]|$zero|$boxed|$omitted|$direct|$named|$raw|$events")
}
