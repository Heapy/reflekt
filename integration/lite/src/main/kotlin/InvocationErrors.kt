package lite

import java.util.concurrent.CancellationException
import kotlin.coroutines.*
import kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn
import kotlinx.reflect.lite.KMutableProperty1
import kotlinx.reflect.lite.KParameter
import kotlinx.reflect.lite.KProperty1
import kotlinx.reflect.lite.full.callSuspend
import kotlinx.reflect.lite.full.isAccessible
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

object AccessObject {
    @JvmStatic private fun hidden(value: Int): Int = value.also { calls++ }
}

class AccessTarget() {
    private var secret = 0
        get() = field.also { calls++ }
        set(value) { calls++; field = value }

    private constructor(n: Int) : this() { calls++ }

    private fun locked(start: Int = 7.also { calls++ }, end: Int): Int {
        calls++
        if (end < 0) throw IllegalAccessException("target")
        return start + end
    }

    protected suspend fun postponed(n: Int): Int {
        calls++
        if (n < 0) throw IllegalArgumentException("target")
        return suspendCoroutine { continuation -> continuation.resume(n) }
    }
}

private suspend fun accessPriority(indexed: Boolean) {
    val type = AccessTarget::class.java.asLite
    val owner = AccessTarget()
    val property = type.members.single { it.name == "secret" } as KMutableProperty1<*, *>
    val static = AccessObject::class.java.asLite.members.single { it.name == "hidden" }
    val fn = type.members.single { it.name == "locked" }
    val ctor = type.constructors.single { it.parameters.size == 1 }
    val async = type.members.single { it.name == "postponed" }
    val receiver = fn.parameters.first()
    val value = fn.parameters.last()
    for (phase in 0..2) {
        val key = "access$phase"
        if (phase != 0) {
            fn.isAccessible = phase == 1
            async.isAccessible = phase == 1
            ctor.isAccessible = phase == 1
            static.isAccessible = phase == 1
            property.isAccessible = phase == 1
        }
        probe("$key.tooFew") { fn.call(owner, 1) }
        probe("$key.tooMany") { fn.call(owner, 1, 2, 3) }
        probe("$key.missingReceiver") { fn.callBy(emptyMap()) }
        probe("$key.missingRequired") { fn.callBy(mapOf(receiver to owner)) }
        probe("$key.badType") { fn.call(owner, 1, "bad") }
        probe("$key.badOwner") { fn.call("bad", 1, 2) }
        probe("$key.nullOwner") { fn.call(null, 1, 2) }
        if (phase == 2) {
            // Both native libraries leave the synthetic default stub accessible after revocation.
            val bad = runCatching { fn.callBy(mapOf(receiver to owner, value to "bad")) }
            val good = runCatching { fn.callBy(mapOf(receiver to owner, value to 2)) }
            if (indexed) {
                check(bad.exceptionOrNull() is IllegalAccessException && good.exceptionOrNull() is IllegalAccessException && calls == 0)
            } else {
                check(bad.exceptionOrNull() is IllegalArgumentException && good.getOrNull() == 9 && calls == 2)
            }
            calls = 0
        } else {
            probe("$key.badDefault") { fn.callBy(mapOf(receiver to owner, value to "bad")) }
            probe("$key.default") { fn.callBy(mapOf(receiver to owner, value to 2)) }
        }
        probe("$key.target") { fn.call(owner, 1, -1) }
        probe("$key.staticNull") { static.call(null, 1) }
        probe("$key.staticBad") { static.call("bad", 1) }
        probe("$key.staticBy") { static.callBy(static.parameters.zip(listOf("bad", 1)).toMap()) }
        probe("$key.static") { static.call(AccessObject, 1) }
        probe("$key.getterFew") { property.getter.call() }
        probe("$key.getter") { property.getter.call(owner) }
        probe("$key.setterFew") { property.setter.call(owner) }
        probe("$key.setterBy") { property.setter.callBy(emptyMap()) }
        probe("$key.setter") { property.setter.call(owner, 5) }
        probe("$key.ctorFew") { ctor.call() }
        probe("$key.ctorBy") { ctor.callBy(emptyMap()) }
        probe("$key.ctor") { ctor.call(1) is AccessTarget }
        probe("$key.rawFew") { async.call(owner, 1) }
        probe("$key.rawContinuation") { async.call(owner, 1, "bad") }
        probe("$key.suspendFew") { async.callSuspend(owner) }
        probe("$key.suspendBad") { async.callSuspend(owner, "bad") }
        probe("$key.suspend") { async.callSuspend(owner, 1) }
        probe("$key.suspendTarget") { async.callSuspend(owner, -1) }
        val supplied = mapOf(receiver to owner, fn.parameters[1] to 5, value to 2)
        val failing = object : Map<KParameter, Any?> by supplied {
            override fun get(key: KParameter): Any? {
                calls++
                throw IllegalStateException("binding")
            }
        }
        probe("$key.bindingError") { fn.callBy(failing) }
        val editing = object : Map<KParameter, Any?> by supplied {
            override fun get(key: KParameter): Any? {
                calls++
                if (key == value) fn.isAccessible = phase != 1
                return supplied[key]
            }
        }
        probe("$key.whileBinding") { fn.callBy(editing) }
    }
}

@Suppress("UNCHECKED_CAST")
suspend fun liteInvocationErrors(indexed: Boolean) {
    accessPriority(indexed)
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
    probe("constructorWrong") { ctor.call(1) }
    probe("constructorWrongBy") { ctor.callBy(mapOf(ctor.parameters.single() to 1)) }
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
    probe("primitiveNullBy") { primitive.callBy(primitive.parameters.zip(listOf(instance, null)).toMap()) }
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
    probe("setterNullBy") { access.setter.callBy(access.setter.parameters.zip(listOf(instance, null)).toMap()) }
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

// Each read of a user-supplied argument map can throw, change state or revoke access.
fun compareArgumentReads() {
    val subject = FailingInvoke("ok")
    val type = FailingInvoke::class.java.asLite
    for (name in listOf("primitive", "wide", "unchanged", "inherited")) {
        val fn = type.members.single { it.name == name }
        val slots = fn.parameters
        val supplied = slots.associateWith { key ->
            when {
                key.index == 0 -> subject
                key.type.classifier == String::class.java.asLite -> "ok"
                else -> key.index
            }
        }
        for (missing in listOf(-1, 0, 1)) {
            val trace = mutableListOf<String>()
            val values = supplied.filterKeys { it.index != missing }
            val arguments = object : Map<KParameter, Any?> by values {
                override fun containsKey(key: KParameter): Boolean {
                    trace += "in${key.index}"
                    return key in values
                }
                override fun get(key: KParameter): Any? {
                    trace += "get${key.index}"
                    return values[key]
                }
            }
            val result = runCatching { fn.callBy(arguments) }.fold({ it }) { it.javaClass.simpleName }
            println("lite argument-reads $name $missing $result $trace $calls")
            calls = 0
        }
    }
}
