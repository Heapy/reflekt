package lite

import kotlinx.reflect.lite.KMutableProperty1
import kotlinx.reflect.lite.full.callSuspend
import kotlinx.reflect.lite.full.isAccessible
import kotlinx.reflect.lite.jvm.kotlinFunction
import kotlinx.reflect.lite.jvm.kotlinProperty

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
    for (name in listOf("hidden", "limited", "delayed", "later")) {
        val fn = checkNotNull(type.declaredMethods.single { it.name == name }.kotlinFunction)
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
