package cases.staticinit

import java.lang.reflect.InvocationTargetException
import kotlin.reflect.KFunction
import kotlin.reflect.full.declaredMemberFunctions

private var entered = 0
private val targetError = IllegalArgumentException("constructor body")

class Repeated(val first: Int, val second: Int, val third: Int) {
    init { entered++ }
}

class Converted(flag: Boolean, amount: Int, label: String?) {
    init {
        entered++
        if (!flag && amount == 0 && label == null) throw targetError
    }

    fun apply(code: Byte, amount: Int) = code + amount + (++entered)
    fun tagged(tag: Char, amount: Int) = tag.code + amount + (++entered)
    fun named(first: Int = ++entered, last: Int) = first + last + (++entered)
}

private fun reject(label: String, action: () -> Any?) {
    val before = entered
    val failure = runCatching(action).exceptionOrNull()
    check(failure is IllegalArgumentException && entered == before) { "$label failed with $failure at $entered" }
    println("case conversion $label ${failure.cause?.javaClass?.simpleName}")
}

@Suppress("UNCHECKED_CAST")
private fun compare(label: String, fn: KFunction<*>, good: List<Any?>, vararg invalid: Pair<Int, Any?>) {
    val typed = fn as Function3<Any?, Any?, Any?, *>
    for ((slot, value) in invalid) {
        val args = good.toMutableList().apply { set(slot, value) }
        val test = "$label-$slot-$value"
        reject("$test-call") { fn.call(args[0], args[1], args[2]) }
        reject("$test-named") { fn.callBy(fn.parameters.zip(args).toMap()) }
        reject("$test-typed") { typed(args[0], args[1], args[2]) }
    }
}

fun compareConversions() {
    val type = Converted::class
    val create = type.constructors.single()
    compare("create", create, listOf(true, 3, "ok"), 0 to null, 0 to 1, 1 to null, 1 to 3.5, 2 to 7)
    @Suppress("UNCHECKED_CAST")
    val typed = create as Function3<Any?, Any?, Any?, *>
    fun fromBody(action: () -> Any?) {
        val before = entered
        val failed = runCatching(action).exceptionOrNull()
        check(failed is InvocationTargetException && failed.cause === targetError && entered == before + 1)
    }
    fromBody { typed(false, 0, null) }
    fromBody { create.call(false, 0, null) }
    fromBody { create.callBy(create.parameters.zip(listOf(false, 0, null)).toMap()) }
    @Suppress("UNCHECKED_CAST")
    val repeated = Repeated::class.constructors.single() as Function3<Any?, Any?, Any?, *>
    reject("last-null") { repeated("bad", 1, null) }
    reject("last-wrong") { repeated(null, 1, "bad") }
    val owner = Converted(true, 3, null)
    val methods = type.declaredMemberFunctions.associateBy { it.name }
    compare("apply", methods.getValue("apply"), listOf(owner, 1.toByte(), 2), 1 to null, 1 to 1, 2 to null, 2 to "bad")
    compare("tag", methods.getValue("tagged"), listOf(owner, 'r', 2), 1 to null, 1 to 2)
    val named = methods.getValue("named")
    val (receiver, _, last) = named.parameters
    reject("before-default") { named.callBy(mapOf(receiver to owner, last to null)) }
    reject("missing") { named.callBy(mapOf(receiver to owner)) }
}

fun main() = compareConversions()
