package boundary

import kotlin.reflect.KFunction

interface Arithmetic {
    infix operator fun plus(x: Int): Int
    operator fun minus(x: Int): Int
}

open class Calculator {
    fun plus(x: Int) = x + 1
    infix fun minus(x: Int) = x - 1
    fun scale(x: Int) = x * 2
}

open class ClassFirst : Calculator(), Arithmetic
class InterfaceFirst : Arithmetic, Calculator()
class Derived : ClassFirst()

private fun describe(sample: Calculator) = sample::class.members
    .filterIsInstance<KFunction<*>>()
    .filter { it.name in setOf("plus", "minus", "scale") }
    .map { fn ->
        val flags = (if (fn.isOperator) "O" else "-") + (if (fn.isInfix) "I" else "-")
        "${fn.name}:${fn.visibility}:$flags:${fn.call(sample, 5)}"
    }.sorted()

fun main() {
    println("method.intersections|" + listOf(Calculator(), ClassFirst(), InterfaceFirst(), Derived())
        .joinToString("|") { describe(it).toString() })
}
