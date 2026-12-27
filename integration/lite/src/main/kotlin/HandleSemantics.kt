package lite

import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.reflect.lite.*
import kotlinx.reflect.lite.full.isAccessible
import kotlinx.reflect.lite.jvm.kotlin as asLite

class AccessorProbe(val value: Int = 1) {
    private constructor(value: String) : this(value.length)
    private var secret = 20
    private var custom = 40
        get() = field + 1
        set(value) { field = value + 1 }
    fun visible() = value
}

fun compareAccessorHandles(indexed: Boolean) {
    checkProtectedConstructor()
    val type = AccessorProbe::class.java.asLite
    if (indexed) checkPublication(type)
    val sample = AccessorProbe()
    val visible = type.members.first { it.name == "visible" }
    visible.isAccessible = true
    check(type.members.first { it.name == "visible" }.isAccessible)
    check(type.members.single { it.name == "visible" }.isAccessible)
    visible.isAccessible = false

    for (name in listOf("secret", "custom")) {
        fun lookup() = type.members.first { it.name == name } as KMutableProperty1<*, *>
        val p = lookup()
        val g = p.getter
        val s = p.setter
        check(runCatching { g.call(sample) }.isFailure)
        g.isAccessible = true
        check(g.isAccessible && p.getter.isAccessible)
        check(g.call(sample) == if (name == "secret") 20 else 41)
        // Default private accessors share one field. Explicit accessors have distinct JVM methods.
        check(s.isAccessible == (name == "secret"))
        check(runCatching { s.call(sample, 70) }.isSuccess == (name == "secret"))
        s.isAccessible = true
        check(p.isAccessible && p.setter.isAccessible)
        s.call(sample, 77)
        check(g.call(sample) == if (name == "secret") 77 else 79)
        if (indexed) {
            val other = lookup()
            check(!other.isAccessible && !other.getter.isAccessible && !other.setter.isAccessible)
            check(runCatching { other.getter.call(sample) }.exceptionOrNull() is IllegalAccessException)
            check(runCatching { other.setter.call(sample, 3) }.exceptionOrNull() is IllegalAccessException)
        }
        g.isAccessible = false
        check(!s.isAccessible)
        check(runCatching { s.call(sample, 71) }.isSuccess == (name == "custom"))
        p.isAccessible = false
        check(!g.isAccessible && !s.isAccessible)
        check(runCatching { g.call(sample) }.isFailure)
        p.isAccessible = true
        check(p.getter.isAccessible && p.setter.isAccessible)
        p.isAccessible = false
    }
    println("lite accessor grants OK")
}

private fun checkPublication(type: KClass<*>) {
    val threads = 8
    val pool = Executors.newFixedThreadPool(threads)
    val barrier = CyclicBarrier(threads)
    try {
        val handles = List(threads) {
            pool.submit<Pair<KCallable<*>, KCallable<*>>> {
                barrier.await(10, TimeUnit.SECONDS)
                type.members.first { it.name == "visible" } to
                    type.constructors.single { it.visibility == KVisibility.PUBLIC }
            }
        }.map { it.get(30, TimeUnit.SECONDS) }
        check(handles.all { it.first === handles.first().first && it.second === handles.first().second })
        val hidden = type.constructors.single { it.visibility == KVisibility.PRIVATE }
        hidden.isAccessible = true
        check(hidden.call("test") is AccessorProbe)
        val other = type.constructors.single { it.visibility == KVisibility.PRIVATE }
        check(!other.isAccessible && runCatching { other.call("new") }.exceptionOrNull() is IllegalAccessException)
    } finally {
        pool.shutdownNow()
    }
}

open class GuardedInput protected constructor(
    val a: Int = next(), val b: Int = next(),
) {
    companion object {
        var count = 0
        fun next(): Int = ++count
    }
    fun value() = a * 10 + b
}

private fun checkProtectedConstructor() {
    fun result(block: () -> Any?): Any? = runCatching(block).getOrElse {
        if (it is IllegalAccessException || it.cause is IllegalAccessException) "denied" else it.javaClass.name
    }
    GuardedInput.count = 0
    val ctor = GuardedInput::class.java.asLite.constructors.single()
    val both = ctor.parameters.zip(listOf(4, 5)).toMap()
    val omitted = mapOf(ctor.parameters.last() to 8)
    val values = listOf(
        result { ctor.callBy(emptyMap()).value() },
        result { ctor.callBy(omitted).value() },
        result { ctor.callBy(both).value() },
        result { ctor.call(4, 5).value() },
        ctor.isAccessible,
    )
    ctor.isAccessible = true
    val opened = listOf(ctor.callBy(both).value(), ctor.call(4, 5).value())
    ctor.isAccessible = false
    val closed = listOf(result { ctor.callBy(both).value() }, result { ctor.callBy(emptyMap()).value() })
    println("lite protected-ctor $values $opened $closed " + GuardedInput.count)
}
