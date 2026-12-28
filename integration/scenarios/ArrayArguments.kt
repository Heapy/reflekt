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

fun compareArrayArguments() {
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
