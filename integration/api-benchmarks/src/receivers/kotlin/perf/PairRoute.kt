package perf

import kotlin.jvm.internal.CallableReference

// Three JVM function inputs including the receiver keep this handle out of SharedFunction.
internal class PairRoute(private val value: Endpoint) {
    private val method = mirror(value.javaClass).members.single { it.name == "combine" }

    fun invoke(first: Int, second: Int) = method.call(value, first, second) as Int

    fun checkReference() {
        check(method is CallableReference && method.boundReceiver === CallableReference.NO_RECEIVER)
        check(method.javaClass.name.startsWith("perf.")) { method.javaClass.name }
    }
}

fun main() {
    val keys = mutableSetOf<Class<*>>()
    for ((i, endpoint) in endpoints().withIndex()) {
        val route = PairRoute(endpoint)
        route.checkReference()
        check(keys.add(endpoint.javaClass))
        check(route.invoke(5, 2) == 1000 + i + 3)
    }
}
