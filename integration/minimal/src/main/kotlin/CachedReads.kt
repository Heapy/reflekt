package minimal

import io.heapy.reflekt.invocation.sharedReader
import java.lang.reflect.InvocationTargetException
import kotlin.reflect.KClass
import kotlin.reflect.KProperty1

class Ticket(val cost: Int, val title: String)
class PairOfCosts(val first: Int, val second: Int)
class ThrowingGet {
    val result: Int get() = throw failure
    companion object { val failure = IllegalStateException() }
}

private class Renderer(private val price: KProperty1<Ticket, Int>) {
    fun render(item: Ticket) = price.get(item)
}

private fun renderPair(p: KProperty1<PairOfCosts, Int>) = p.get(PairOfCosts(7, 9))
private fun readItem(p: KProperty1<Item, Int>) = p.get(Item())
private fun readError(p: KProperty1<ThrowingGet, Int>) = p.get(ThrowingGet())
private inline fun <reified T> handle(type: KClass<*>, name: String): T =
    type.members.single { it.name == name } as T

internal fun verifyCachedReads() {
    val ticket = Ticket(12, "Family")
    val price = handle<KProperty1<Ticket, Int>>(Ticket::class, "cost")
    check(Renderer(price).render(ticket) == 12 && price.call(ticket) == 12)
    val raw = handle<KProperty1<Any?, *>>(Ticket::class, "cost")
    check(runCatching { raw.get(1) }.exceptionOrNull() is IllegalArgumentException)
    check(runCatching { raw.get(null) }.exceptionOrNull() is NullPointerException)
    val failing = handle<KProperty1<ThrowingGet, Int>>(ThrowingGet::class, "result")
    val failure = runCatching { readError(failing) }.exceptionOrNull()
    check(failure is InvocationTargetException && failure.cause === ThrowingGet.failure)
    val title = handle<KProperty1<Ticket, String>>(Ticket::class, "title")
    val pair = handle<KProperty1<PairOfCosts, Int>>(PairOfCosts::class, "second")
    val remote = handle<KProperty1<Item, Int>>(Item::class, "id")
    check(renderPair(pair) == 9 && readItem(remote) == 7)
    check(sharedReader(price) == null && sharedReader(failing) == null)
    val enabled = System.getProperty("sharedReferences", "true").toBooleanStrict()
    for (other in listOf(title, pair, remote)) {
        check((sharedReader(other) != null) == enabled) { "Unexpected specialization for ${other.name}" }
    }
}
