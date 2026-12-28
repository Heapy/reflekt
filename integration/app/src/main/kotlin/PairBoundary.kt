package demo

import io.heapy.reflekt.Reflekt
import io.heapy.reflekt.resolution.setIndexedAccessible
import java.lang.reflect.InvocationTargetException
import kotlin.reflect.KClass

class PairBoundary(val seed: Int, val next: Int = seed + 1) {
    var calls = 0
    var defaults = 0
    val failure = IllegalArgumentException("target")

    fun add(delta: Int = next.also { defaults++ }): Int {
        calls++
        if (delta < 0) throw failure
        return seed + delta
    }

    fun plain(delta: Int): Int {
        calls++
        if (delta < 0) throw failure
        return seed + delta
    }

    fun <T> echo(value: T): T = value
    private fun hidden(delta: Int): Int = seed + delta
}

internal fun verifyPairs(type: KClass<PairBoundary>) {
    val constructor = type.constructors.single()
    val item = constructor.callBy(mapOf(constructor.parameters.first() to 20))
    check(item.next == 21)
    check((constructor as (Int, Int) -> PairBoundary)(20, 42).next == 42)

    val literal = PairBoundary::class.members.single { it.name == "add" } as (PairBoundary, Int) -> Int
    check(literal(item, 22) == 42)
    val method = type.members.single { it.name == "add" }
    check(method == PairBoundary::add && PairBoundary::add == method)
    check(method.hashCode() == PairBoundary::add.hashCode())
    val erased = method as (Any?, Any?) -> Any?
    check(erased(item, 22.toByte()) == 42)
    check(method.call(item, 22.toShort()) == 42)
    check(item.calls == 3 && item.defaults == 0)
    check(method.callBy(mapOf(method.parameters.first() to item)) == 41)
    check(item.calls == 4 && item.defaults == 1)
    check(runCatching { erased(null, 1) }.exceptionOrNull() is NullPointerException)
    check(runCatching { erased("receiver", 1) }.exceptionOrNull() is IllegalArgumentException)
    for (bad in listOf(null, "delta", 1L)) {
        check(runCatching { erased(item, bad) }.exceptionOrNull() is IllegalArgumentException)
    }
    check(item.calls == 4 && item.defaults == 1)
    val failure = runCatching { erased(item, -1) }.exceptionOrNull()
    check(failure is InvocationTargetException && failure.cause === item.failure)
    check(item.calls == 5 && item.defaults == 1)

    // A non-defaulted method is also eligible for inline caller checks. Its shared
    // body must still leave exactly one exception boundary on all three entry paths.
    val plain = type.members.single { it.name == "plain" }
    val raw = plain as (PairBoundary, Int) -> Int
    val negative = mapOf(plain.parameters[0] to item, plain.parameters[1] to -1)
    val failures = listOf(
        runCatching { raw(item, -1) },
        runCatching { plain.call(item, -1) },
        runCatching { plain.callBy(negative) },
    )
    for (result in failures) {
        val cause = result.exceptionOrNull()
        check(cause is InvocationTargetException && cause.cause === item.failure) { "Unexpected pair failure $cause" }
    }
    check(runCatching { plain.call(item, "wrong") }.exceptionOrNull() is IllegalArgumentException)
    check(item.calls == 8)

    val echo = type.members.single { it.name == "echo" } as (PairBoundary, Any?) -> Any?
    check(echo(item, item) === item && echo(item, null) == null)

    // Reflekt handles keep per-lookup grants even in the control run with automatic rewriting off.
    fun restricted() = Reflekt.methods<PairBoundary>().single { it.name == "hidden" }
    val hidden = restricted()
    val invoke = hidden as (PairBoundary, Int) -> Int
    check(runCatching { invoke(item, 22) }.exceptionOrNull() is IllegalAccessException)
    setIndexedAccessible(hidden, true)
    check(invoke(item, 22) == 42)
    check(runCatching { restricted().call(item, 22) }.exceptionOrNull() is IllegalAccessException)
    setIndexedAccessible(hidden, false)
    check(runCatching { invoke(item, 22) }.exceptionOrNull() is IllegalAccessException)
}
