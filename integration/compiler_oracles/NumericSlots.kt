package frozen

import external.PlatformNumbers
import kotlin.reflect.KCallable

class Integers : PlatformNumbers<Int?>()

open class Quota<T : Int?> {
    fun update(input: T) = input
    fun require(input: T & Any) = input
}

class Limit : Quota<Int>()

// Every input here targets a boxed JVM slot. A Byte would widen only for an int.
private fun KCallable<*>.narrow(owner: Any, named: Boolean): String = try {
    val input = 7.toByte()
    val result = if (named) {
        val parameters = this.parameters
        this.callBy(mapOf(parameters[0] to owner, parameters[1] to input))
    } else this.call(owner, input)
    result.toString()
} catch (_: IllegalArgumentException) {
    "rejected"
}

private fun probe(owner: Any, vararg names: String): String {
    val methods = owner::class.members.associateBy { it.name }
    return names.joinToString("|") { name ->
        val method = methods.getValue(name)
        method.narrow(owner, false) + "|" + method.narrow(owner, true)
    }
}

fun main() {
    val java = probe(Integers(), "boxed", "enhanced", "optional", "constrained")
    val generic = probe(Quota<Int?>(), "update", "require")
    val concrete = probe(Limit(), "update", "require")
    println("slots.numbers|$java|$generic|$concrete")
}
