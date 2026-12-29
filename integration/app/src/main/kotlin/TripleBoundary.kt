package demo

import java.lang.reflect.InvocationTargetException
import kotlin.reflect.KClass

class TripleBoundary(val seed: Int) {
    val failure = IllegalArgumentException("from target")
    var calls = 0

    fun difference(left: Int, right: Int?): Int? {
        calls++
        if (left < 0) throw failure
        return right?.let { seed + left - it }
    }

    fun labels(prefix: String, vararg labels: String): String = labels.joinToString(prefix = prefix)
}

internal fun verifyTriples(type: KClass<TripleBoundary>) {
    val row = TripleBoundary(40)
    val method = type.members.single { it.name == "difference" }
    check(method == TripleBoundary::difference && TripleBoundary::difference == method)
    check((method as (TripleBoundary, Int, Int?) -> Int?)(row, 5, 3) == 42)
    val (owner, left, right) = method.parameters
    check(method.call(row, 5.toByte(), 2) == 43)
    check(method.callBy(mapOf(right to null, owner to row, left to 3.toShort())) == null)
    check(row.calls == 3)

    // The primitive slot widens a Byte. The nullable slot requires the boxed Integer.
    for (rejected in listOf(
        runCatching { method.call(row, 3, 1.toByte()) },
        runCatching { method.callBy(mapOf(left to 1L, right to null, owner to row)) },
        runCatching { method.call(row, 3) },
    )) check(rejected.exceptionOrNull() is IllegalArgumentException)
    check(row.calls == 3)
    for (result in listOf(
        runCatching { method.call(row, -1, null) },
        runCatching { method.callBy(mapOf(owner to row, left to -1, right to 0)) },
    )) {
        val cause = result.exceptionOrNull()
        check(cause is InvocationTargetException && cause.cause === row.failure)
    }
    check(row.calls == 5)

    val labels = type.members.single { it.name == "labels" }
    check(labels.call(row, ">", arrayOf("alpha", "beta")) == ">alpha, beta")
    check(labels.callBy(mapOf(labels.parameters[1] to ">", labels.parameters[0] to row)) == ">")
}
