package cases

import kotlin.reflect.KCallable
import kotlin.reflect.KMutableProperty
import kotlin.reflect.jvm.isAccessible

class ArrayTarget(val failure: RuntimeException) {
    var calls = 0
    var slots = emptyArray<Any?>()

    private fun fail(value: Int): Int {
        calls++
        check(value == 1)
        slots[slots.lastIndex] = null
        throw failure
    }

    fun <T : CharSequence> wide(head: Int, middle: T, vararg tail: Long): Int {
        check(head == 1 && middle.toString() == "test" && tail.contentEquals(longArrayOf(2)))
        return fail(head)
    }

    private var secret: Int
        get() = fail(1)
        set(value) { fail(value) }
}

private val wideSlots = arrayOf<Any?>(1, 2, 3, 4)
private val shortSlots = arrayOf<Any?>(1, 2, 3)
private val pairSlots = arrayOf<Any?>(1, 2)

class BorrowedWide(a: Int, b: Int, c: Int, d: Int) {
    companion object { init { wideSlots[3] = 90 } }
    val sum = a + b + c + d
}

class BorrowedShort(a: Int, b: Int, c: Int = error("explicit argument lost")) {
    companion object { init { shortSlots[2] = null } }
    val sum = a + b + c
}

class BorrowedPair(a: Int, b: Int) {
    companion object { init { pairSlots[1] = 90 } }
    val sum = a + b
}

open class ArrayBase<T> {
    var calls = 0
    var defaults = 0

    fun wide(a: Int, b: Int, vararg entries: T): Int {
        calls++
        return a + b + entries.size
    }

    fun fail(entries: Array<T>): Nothing {
        calls++
        throw IllegalArgumentException("body ${entries.size}")
    }

    fun omitted(prefix: Int = 7, entries: Array<T>): Int {
        calls++
        return prefix + entries.size
    }

    fun nullableFailure(entries: Array<T>?): Nothing {
        calls++
        throw IllegalArgumentException("body ${entries?.size}")
    }

    fun nested(prefix: Int = 7.also { defaults++ }, entries: Array<Array<T>?>?): Int {
        calls++
        return prefix + (entries?.size ?: 0)
    }
}

class ArrayChild : ArrayBase<String>()

open class BoundedArrays<T : CharSequence> {
    var calls = 0
    fun size(first: Int, second: Int, rest: Array<T>): Int {
        calls++
        return first + second + rest.size
    }

    fun nullableSize(first: Int, second: Int, rest: Array<T>?): Int {
        calls++
        return first + second + (rest?.size ?: 0)
    }
}

class ArrayStrings : BoundedArrays<String>()

open class Varargs<T>(val fallback: Array<T>) {
    var defaults = 0
    fun collect(prefix: Int = ++defaults, vararg items: T) = "$prefix/${items.javaClass.typeName}/${items.size}"
    fun preset(vararg items: T = fallback) = items.single()
    fun <U : T> bounded(vararg items: U) = items.javaClass.typeName
}

class StringVarargs : Varargs<String>(arrayOf("saved"))
class BoxedVarargs : Varargs<Int>(arrayOf(7))

private fun projectedVarargs() {
    val strings = StringVarargs()
    val boxed = BoxedVarargs()
    val collect = StringVarargs::class.members.single { it.name == "collect" }
    val receiver = mapOf(collect.parameters.first() to strings)
    val omitted = collect.callBy(receiver)
    val explicit = collect.callBy(receiver + (collect.parameters.last() to arrayOf<Any>(7)))
    val bound = strings::collect.callBy(emptyMap())
    println("case supplied-vararg $explicit ${strings::preset.callBy(emptyMap())} ${strings.defaults}")
    fun bounded(target: Any): Any? {
        val fn = target::class.members.single { it.name == "bounded" }
        return runCatching { fn.callBy(mapOf(fn.parameters.first() to target)) }.getOrElse { it.javaClass.simpleName }
    }
    println("case method-vararg ${bounded(strings)}")
    // Full 2.5.0 uses the erased parent classifier for T and a primitive array for U : Int.
    println("projected-vararg $omitted $bound ${bounded(boxed)}")
}

private fun inheritedArrays() {
    val child = ArrayChild()
    val bounded = ArrayStrings()
    val members = ArrayChild::class.members
    val wide = members.single { it.name == "wide" }
    val fail = members.single { it.name == "fail" }
    val omitted = members.single { it.name == "omitted" }
    val size = ArrayStrings::class.members.single { it.name == "size" }

    fun trial(label: String, run: () -> Any?) {
        val result = runCatching(run)
        val exception = result.exceptionOrNull()
        println("case inherited-array $label " + listOf(result.getOrNull(), exception?.javaClass?.simpleName,
            exception?.cause?.javaClass?.simpleName, child.calls, bounded.calls))
    }

    for (x in listOf(arrayOf<Any>("x"), arrayOf<CharSequence>("y"), arrayOf("z"), intArrayOf(1))) {
        trial("wide") { wide.call(child, 1, 2, x) }
        trial("short") { fail.call(child, x) }
        trial("bounded") { size.call(bounded, 1, 2, x) }
        trial("omitted") { omitted.callBy(mapOf(omitted.parameters[0] to child, omitted.parameters[2] to x)) }
    }
}

// Substitution exposes String arrays. The JVM still accepts Object[] and CharSequence[] here.
private fun nullableArrays() {
    val child = ArrayChild()
    val bounded = ArrayStrings()
    val members = ArrayChild::class.members
    val fail = members.single { it.name == "nullableFailure" }
    val nested = members.single { it.name == "nested" }
    val size = ArrayStrings::class.members.single { it.name == "nullableSize" }

    fun trial(label: String, run: () -> Any?) {
        val result = runCatching(run)
        val error = result.exceptionOrNull()
        println("case nullable-array $label " + listOf(result.getOrNull(), error?.javaClass?.simpleName,
            error?.cause?.javaClass?.simpleName, child.calls, child.defaults, bounded.calls))
    }

    trial("target") { fail.call(child, arrayOf<Any>("x")) }
    trial("bounded") { size.call(bounded, 1, 2, arrayOf<CharSequence>("y")) }
    trial("wrong-bound") { size.call(bounded, 1, 2, arrayOf<Any>("z")) }
    fun omitted(value: Any?) = nested.callBy(mapOf(nested.parameters.first() to child, nested.parameters.last() to value))
    trial("default") { omitted(arrayOf(arrayOf<Any>("x"))) }
    trial("wrong-rank") { omitted(arrayOf<Any>("x")) }
    trial("absent-array") { omitted(null) }
}

fun compareArrayArguments() {
    inheritedArrays()
    nullableArrays()
    projectedVarargs()
    val fail = ArrayTarget::class.members.single { it.name == "fail" }
    val wide = forJava(ArrayTarget::class.members.single { it.name == "wide" })
    val property = ArrayTarget::class.members.single { it.name == "secret" } as KMutableProperty<*>
    fail.isAccessible = true
    property.isAccessible = true
    val original = arrayOfNulls<Any>(1)
    val witness = object : KCallable<Any?> by fail {
        override fun call(vararg args: Any?) = args === original
    }
    check(ArrayCaller.call(witness, original) == true)

    // A class initializer can mutate an array supplied by a Java caller before the constructor runs.
    val wideSum = (ArrayCaller.call(forJava(::BorrowedWide), wideSlots) as BorrowedWide).sum
    println("case borrowed-constructors wide $wideSum ${wideSlots.last()}")
    val pairSum = (ArrayCaller.call(forJava(::BorrowedPair), pairSlots) as BorrowedPair).sum
    println("case borrowed-constructors pair $pairSum ${pairSlots.last()}")
    val shortSum = (ArrayCaller.call(forJava(::BorrowedShort), shortSlots) as BorrowedShort).sum
    println("case borrowed-constructors short $shortSum ${shortSlots.last()}")

    fun checkCall(label: String, callable: KCallable<*>, cause: RuntimeException, vararg values: Any?) {
        val target = ArrayTarget(cause)
        target.slots = arrayOf(target, *values)
        val error = checkNotNull(runCatching { ArrayCaller.call(callable, target.slots) }.exceptionOrNull())
        println("case borrowed $label " + listOf(cause.javaClass.simpleName, error.javaClass.simpleName,
            error.cause === cause, target.calls, target.slots.last() == null))
    }

    for (cause in listOf(IllegalArgumentException(), NullPointerException(), ClassCastException(), IllegalStateException())) {
        checkCall("method", fail, cause, 1)
        checkCall("wide", wide, cause, 1.toByte(), "test", longArrayOf(2))
        checkCall("property", property, cause)
        checkCall("getter", property.getter, cause)
        checkCall("setter", property.setter, cause, 1.toByte())
    }
    checkCall("bad-bound", wide, IllegalArgumentException(), 1, 0, longArrayOf(2))
    checkCall("bad-vararg", wide, IllegalArgumentException(), 1, "test", intArrayOf(2))
    checkCall("bad-method", fail, IllegalArgumentException(), "wrong")
    checkCall("bad-setter", property.setter, IllegalArgumentException(), null)
}
