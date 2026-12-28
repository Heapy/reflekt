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
