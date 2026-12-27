package lite

import kotlinx.reflect.lite.KCallable
import kotlinx.reflect.lite.KMutableProperty1
import kotlinx.reflect.lite.full.callSuspend
import kotlinx.reflect.lite.full.isAccessible
import kotlinx.reflect.lite.jvm.kotlinFunction
import kotlinx.reflect.lite.jvm.kotlinProperty
import kotlinx.reflect.lite.jvm.kotlin as asLite

open class DirectAccess {
    var calls = 0
    private var secret = 7
    private var custom = 11
        get() = field.also { calls++ }
        set(value) { calls++; field = value }
    protected var guarded = 9
    private fun hidden() = ++calls
    protected fun limited() = ++calls
    private suspend fun delayed() = ++calls
    protected suspend fun later() = ++calls
}

suspend fun compareDirectAccess() {
    val type = DirectAccess::class.java
    val owner = DirectAccess()
    fun compareIdentity(name: String, direct: KCallable<*>) {
        val handle = type.asLite.members.single { it.name == name }
        println("lite checked-identity $name " + listOf(
            direct == handle, handle == direct, direct.hashCode() == handle.hashCode(),
            hashMapOf(handle to 2)[direct], hashMapOf(direct to 1)[handle],
        ))
        if (System.getProperty("expectIndexed").toBoolean()) {
            direct.isAccessible = true
            try {
                check(direct.isAccessible && !handle.isAccessible)
            } finally {
                direct.isAccessible = false
            }
        }
    }
    for (name in listOf("hidden", "limited", "delayed", "later")) {
        val fn = checkNotNull(type.declaredMethods.single { it.name == name }.kotlinFunction)
        compareIdentity(name, fn)
        val results = mutableListOf<Any?>()
        repeat(3) { step ->
            if (step > 0) fn.isAccessible = step == 1
            results += fn.isAccessible
            if (!fn.isSuspend) {
                results += direct { fn.call(owner) }
                results += direct { fn.callBy(mapOf(fn.parameters.single() to owner)) }
            }
            results += direct { fn.callSuspend(owner) }
            results += owner.calls
        }
        println("lite direct-access $name $results")
    }
    for (name in listOf("secret", "custom", "guarded")) {
        val field = type.getDeclaredField(name).kotlinProperty as KMutableProperty1<*, *>
        compareIdentity(name, field)
        val results = mutableListOf<Any?>()
        repeat(3) { step ->
            if (step > 0) field.isAccessible = step == 1
            results += field.isAccessible
            results += direct { field.call(owner) }
            results += direct { field.getter.call(owner) }
            results += direct { field.setter.call(owner, 42) }
            results += owner.calls
        }
        println("lite direct-access $name $results")
    }
}

private suspend fun direct(block: suspend () -> Any?): Any? =
    runCatching { block() }.getOrElse { it.javaClass.name }
