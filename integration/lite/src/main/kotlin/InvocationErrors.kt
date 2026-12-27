package lite

import java.util.concurrent.CancellationException
import kotlin.coroutines.*
import kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn
import kotlinx.reflect.lite.KMutableProperty1
import kotlinx.reflect.lite.KProperty1
import kotlinx.reflect.lite.full.callSuspend
import kotlinx.reflect.lite.jvm.kotlin as asLite

private var calls = 0

private fun failure(): Nothing {
    calls++
    throw IllegalStateException("target", UnsupportedOperationException("cause"))
}

open class FailureParent {
    open fun inherited(text: String = failure()) = text
    open fun wide(a: String = failure(), b: Int = 1, c: Int = 2, d: Int = 3) = a + b + c + d
    open fun unchanged(text: String = failure()) = text
}

class ThrowsAny {
    override fun toString(): String = throw ClassCastException()
    override fun hashCode(): Int = throw IllegalArgumentException()
    override fun equals(other: Any?): Boolean = throw NullPointerException()
}

class FailingInvoke(val name: String = failure()) : FailureParent() {
    inner class Nested(val text: String = "default") { init { calls++ } }
    inner class Listed(val values: List<String>)
    init { if (name == "fail") failure() }
    override fun inherited(text: String) = text
    override fun wide(a: String, b: Int, c: Int, d: Int) = a + b + c + d
    val readOnly: Int get() = failure()
    var access: Int
        get() = failure()
        set(value) { failure() }
    fun explode(n: Int = failure()): String = failure()
    fun primitive(n: Int) = n
    fun input(text: String) = text
    fun defaultBad(first: Int = 0.also { calls++; throw IllegalArgumentException() }) = first
    suspend fun now(text: String = "default") = text.also { calls++ }
    suspend fun inspecting(expected: Any?): Boolean = suspendCoroutineUninterceptedOrReturn { it === expected }
    suspend fun async(step: String): String {
        if (step == "fail") failure()
        if (step == "cancel") throw CancellationException("initial")
        return suspendCoroutine { waiting = it }
    }
}

private var waiting: Continuation<String>? = null

private fun reportFailure(name: String, outcome: Result<Any?>) {
    val error = outcome.exceptionOrNull()
    val value = if (error == null) outcome.getOrNull() else generateSequence(error) { it.cause }
        .take(6).joinToString("/") { it.javaClass.name }
    println("lite errors.$name $value $calls")
    calls = 0
}

private inline fun probe(name: String, block: () -> Any?) = reportFailure(name, runCatching(block))

@Suppress("UNCHECKED_CAST")
suspend fun liteInvocationErrors(indexed: Boolean) {
    for (owner in listOf(FailureParent::class.java, FailingInvoke::class.java, ThrowsAny::class.java)) {
        val members = owner.asLite.members
        for (name in listOf("toString", "hashCode", "equals")) {
            val fn = members.single { it.name == name }
            val key = "${owner.simpleName}.$name"
            val args = if (name == "equals") arrayOf("other", "other") else arrayOf("other")
            probe("$key.call") { fn.call(*args) }
            val values = listOf(ThrowsAny(), "other")
            probe("$key.by") { fn.callBy(fn.parameters.zip(values).toMap()) }
        }
    }
    val instance = FailingInvoke("ok")
    val type = FailingInvoke::class.java.asLite
    val ctor = type.constructors.single()
    val method = type.members.single { it.name == "explode" }
    val input = type.members.single { it.name == "input" }
    val primitive = type.members.single { it.name == "primitive" }
    val access = type.members.single { it.name == "access" } as KMutableProperty1<FailingInvoke, Int>
    val readOnly = type.members.single { it.name == "readOnly" } as KProperty1<FailingInvoke, Int>
    val async = type.members.single { it.name == "async" }
    probe("constructor") { ctor.call("fail") }
    probe("constructorDefault") { ctor.callBy(emptyMap()) }
    val nested = FailingInvoke.Nested::class.java.asLite.constructors.single()
    val named = mapOf(nested.parameters.first() to instance)
    if (indexed) {
        check(nested.call(instance, "ok").text == "ok")
        check(nested.callBy(named).text == "default" && calls == 2)
        calls = 0
    } else {
        // Lite 1.2.0-RC counts the outer instance twice unless a JVM generic Signature omits it.
        check(runCatching { nested.call(instance, "ok") }.exceptionOrNull() is IllegalArgumentException)
        check(runCatching { nested.callBy(named) }.exceptionOrNull() is IllegalArgumentException && calls == 0)
    }
    val listed = FailingInvoke.Listed::class.java.asLite.constructors.single()
    probe("innerGeneric") { listed.call(instance, listOf("entry")).values }
    probe("call") { method.call(instance, 1) }
    probe("callBy") { method.callBy(mapOf(method.parameters.first() to instance)) }
    for (name in listOf("inherited", "wide", "unchanged")) {
        val inherited = type.members.single { it.name == name }
        probe("$name.optional") { inherited.parameters.map { it.isOptional } }
        probe(name) { inherited.callBy(mapOf(inherited.parameters.first() to instance)) }
    }
    probe("callSuspend") { method.callSuspend(instance, 1) }
    probe("count") { method.call(instance) }
    probe("missing") { method.callBy(emptyMap()) }
    probe("nullReceiver") { method.call(null, 1) }
    probe("wrongReceiver") { method.call("bad", 1) }
    val defaultBad = type.members.single { it.name == "defaultBad" }
    probe("nullReceiverDefault") { defaultBad.callBy(mapOf(defaultBad.parameters.first() to null)) }
    probe("primitiveNull") { primitive.call(instance, null) }
    probe("primitiveType") { primitive.call(instance, "bad") }
    probe("primitiveWidth") { primitive.call(instance, 1.toShort()) }
    probe("primitiveChar") { primitive.call(instance, 'k') }
    probe("primitiveNarrow") { primitive.call(instance, 1L) }
    probe("referenceNull") { input.call(instance, null) }
    probe("referenceType") { input.call(instance, 42) }
    probe("propertyCall") { access.call(instance) }
    probe("propertyGet") { access.get(instance) }
    probe("propertySet") { access.set(instance, 7) }
    probe("getterCall") { access.getter.call(instance) }
    probe("setterCall") { access.setter.call(instance, 7) }
    probe("setterType") { access.setter.call(instance, "bad") }
    probe("readOnlyCall") { readOnly.call(instance) }
    probe("readOnlyGet") { readOnly.get(instance) }
    val genericAccess = access as KMutableProperty1<Any?, Any?>
    val genericRead = readOnly as KProperty1<Any?, Any?>
    probe("propertyGetReceiver") { genericAccess.get("bad") }
    probe("propertySetType") { genericAccess.set(instance, "bad") }
    probe("propertySetNull") { genericAccess.set(instance, null) }
    probe("propertySetNarrow") { genericAccess.set(instance, 1L) }
    probe("propertyReadReceiver") { genericRead.get("bad") }
    probe("propertyReadNull") { genericRead.get(null) }
    probe("asyncCall") { async.callSuspend(instance, "fail") }
    probe("asyncCancel") { async.callSuspend(instance, "cancel") }
    val now = type.members.single { it.name == "now" }
    probe("rawMissing") { now.call(instance, "text") }
    probe("rawBad") { now.call(instance, "text", "oops") }
    probe("rawNull") { now.call(instance, "text", null) }
    probe("rawFailure") { async.call(instance, "fail", null) }
    probe("rawBy") { now.callBy(mapOf(now.parameters.first() to instance, now.parameters.last() to "x")) }
    probe("rawByDefault") { now.callBy(mapOf(now.parameters.first() to instance)) }
    val inspecting = type.members.single { it.name == "inspecting" }
    val completion = Continuation<Boolean>(EmptyCoroutineContext) { error("unexpected resume") }
    probe("rawIdentity") { inspecting.call(instance, completion, completion) }
    probe("rawIntrinsic") { inspecting.call(instance, null, null) }
    val operation: suspend () -> Any? = { async.callSuspend(instance, "wait") }
    var completed = 0
    operation.startCoroutine(Continuation(EmptyCoroutineContext) { completed++; reportFailure("cancelled", it) })
    check(completed == 0)
    checkNotNull(waiting).resumeWithException(CancellationException())
    waiting = null
    check(completed == 1)
}
