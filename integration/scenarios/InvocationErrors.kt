package cases

import java.util.concurrent.CancellationException
import kotlin.coroutines.*
import kotlin.reflect.KClass
import kotlin.reflect.KMutableProperty1
import kotlin.reflect.KProperty1
import kotlin.reflect.full.*

private val events = mutableListOf<String>()
private var pending: Continuation<String>? = null

private fun failure(event: String): Nothing {
    events += event
    throw IllegalStateException(event, UnsupportedOperationException("cause"))
}

open class FailureParent {
    open fun inherited(value: String = failure("base")) = value
    open fun inheritedWide(a: String = failure("baseWide"), b: Int = 1, c: Int = 2, d: Int = 3) = a + b + c + d
    open suspend fun inheritedAsync(a: String = failure("baseAsync"), b: Int = 1, c: Int = 2, d: Int = 3) = a + b + c + d
}

class FailingInvoke(val name: String = failure("defaultCtor")) : FailureParent() {
    init { if (name == "fail") failure("constructor") }
    override fun inherited(value: String) = value
    override fun inheritedWide(a: String, b: Int, c: Int, d: Int) = nested()
    override suspend fun inheritedAsync(a: String, b: Int, c: Int, d: Int) = async(a)
    val readOnly: Int get() = failure("readOnly")
    var access: Int
        get() = failure("getter")
        set(value) { failure("setter$value") }
    fun explode(n: Int = failure("default")): String = failure("body$n")
    fun primitive(n: Int) = n.also { events += "primitive" }
    fun narrow(n: Short) = n
    fun large(n: Long) = n
    fun single(n: Float) = n
    fun real(n: Double) = n
    fun number(n: Number) = n
    fun late(first: Int = 1.also { events += "earlier" }, second: Int) = first + second
    fun widthThrow(n: Int): Int { events += "width$n"; throw ClassCastException() }
    fun input(text: String) = text.also { events += "input" }
    fun lateNull(text: String, tail: Int = 1.also { events += "tail" }) = text + tail
    fun genericInt(n: Int?) = n.also { events += "boxed" }
    fun <T : CharSequence> genericText(text: T) = text.also { events += "genericText" }
    fun <T> multipleBounds(value: T): String where T : CharSequence, T : Number {
        events += "multi"
        throw ClassCastException()
    }
    fun defaultNull(first: Int = 0.also { events += "null"; throw NullPointerException() }) = first
    fun defaultBad(first: Int = 0.also { events += "bad"; throw IllegalArgumentException() }) = first
    fun defaultValue(first: Int = 0.also { events += "value" }) = first
    fun assertion(): String = throw AssertionError()
    fun cast(value: Any) = (value as String).also { events += "cast" }
    fun nested(): String = throw java.lang.reflect.InvocationTargetException(IllegalStateException())
    fun nullBody(): String = throw NullPointerException()
    fun invalid(): String = throw IllegalArgumentException()
    suspend fun now(text: String = "default") = text.also { events += "now" }
    suspend fun requiresContinuation(text: String = "default") = suspendCoroutine<String> {
        events += "suspend"
        it.resume(text)
    }
    suspend fun async(step: String = failure("asyncDefault")): String {
        if (step == "fail") failure("sync")
        if (step == "cancel") throw CancellationException("initial")
        events += "wait"
        return suspendCoroutine { pending = it }
    }
}

private fun result(name: String, outcome: Result<Any?>) {
    val error = outcome.exceptionOrNull()
    val value = if (error == null) outcome.getOrNull() else generateSequence(error) { it.cause }
        .take(6).joinToString("/") { it.javaClass.name }
    println("case errors.$name $value $events")
    events.clear()
}

private inline fun probe(name: String, block: () -> Any?) = result(name, runCatching(block))

private fun resumeFailure(name: String, error: Throwable, block: suspend () -> Any?) {
    var count = 0
    block.startCoroutine(Continuation(EmptyCoroutineContext) { count++; result(name, it) })
    check(count == 0)
    val waiting = checkNotNull(pending)
    pending = null
    waiting.resumeWithException(error)
    check(count == 1)
}

@Suppress("UNCHECKED_CAST")
suspend fun invocationErrors(type: KClass<FailingInvoke> = FailingInvoke::class) {
    val instance = FailingInvoke("ok")
    val ctor = type.constructors.single()
    val method = type.members.single { it.name == "explode" }
    val member = method.parameters.first()
    val bound = instance::explode
    val input = type.members.single { it.name == "input" }
    val primitive = type.members.single { it.name == "primitive" }
    val access = type.members.single { it.name == "access" } as KMutableProperty1<FailingInvoke, Int>
    val readOnly = type.members.single { it.name == "readOnly" } as KProperty1<FailingInvoke, Int>
    val async = type.members.single { it.name == "async" }
    val receiver = mapOf(async.instanceParameter!! to instance)
    probe("constructor") { ctor.call("fail") }
    probe("constructorDefault") { ctor.callBy(emptyMap()) }
    probe("constructorType") { ctor.call(1) }
    probe("constructorNull") { ctor.call(null) }
    probe("call") { method.call(instance, 1) }
    probe("fused") { type.members.single { it.name == "explode" }.call(instance, 1) }
    probe("callBy") { method.callBy(mapOf(member to instance)) }
    probe("boundCall") { bound.call(1) }
    probe("boundBy") { bound.callBy(emptyMap()) }
    for (name in listOf("inherited", "inheritedWide")) {
        val inherited = type.members.single { it.name == name }
        probe(name) { inherited.callBy(mapOf(inherited.instanceParameter!! to instance)) }
    }
    val wide = instance::inheritedWide
    probe("wideExplicit") { wide.call("a", 1, 2, 3) }
    probe("wideOmitted") { wide.callBy(mapOf(wide.parameters.first() to "a")) }
    val inheritedAsync = instance::inheritedAsync
    probe("wideSuspendDefault") { inheritedAsync.callSuspendBy(emptyMap()) }
    probe("wideSuspendSync") { inheritedAsync.callSuspendBy(mapOf(inheritedAsync.parameters.first() to "fail")) }
    resumeFailure("wideSuspendResumed", CancellationException()) {
        inheritedAsync.callSuspendBy(mapOf(inheritedAsync.parameters.first() to "wait"))
    }
    probe("callSuspend") { method.callSuspend(instance, 1) }
    probe("callSuspendBy") { method.callSuspendBy(mapOf(member to instance)) }
    probe("argument") { method.call(instance, failure("argument")) }
    probe("count") { method.call(instance) }
    probe("missing") { method.callBy(emptyMap()) }
    probe("nullReceiver") { method.call(null, 1) }
    probe("nullReceiverDefault") { method.callBy(mapOf(member to null)) }
    for (name in listOf("defaultNull", "defaultBad", "defaultValue")) {
        val fn = type.members.single { it.name == name }
        probe(name) { fn.callBy(mapOf(fn.instanceParameter!! to null)) }
    }
    probe("wrongReceiver") { method.call("bad", 1) }
    probe("primitiveNull") { primitive.call(instance, null) }
    probe("primitiveType") { primitive.call(instance, "bad") }
    probe("primitiveWidth") { primitive.call(instance, 1.toShort()) }
    probe("primitiveChar") { primitive.call(instance, 'k') }
    probe("nullWidth") { instance::genericInt.call(1.toShort()) }
    probe("primitiveNarrow") { primitive.call(instance, 1L) }
    for (fn in listOf(instance::narrow, instance::primitive, instance::large, instance::single, instance::real, instance::number)) {
        for (value in listOf(1.toByte(), 2.toShort(), 'c', 4, 16777217L, 6.5f, 7.5)) {
            probe("widen." + fn.name + "." + value) { fn.call(value) }
        }
    }
    probe("widthBody") { instance::widthThrow.call(2.toByte()) }
    val late = instance::late
    probe("lateInvalid") { late.callBy(mapOf(late.parameters.last() to "bad")) }
    probe("lateWidth") { late.callBy(mapOf(late.parameters.last() to 2.toByte())) }
    probe("referenceNull") { input.call(instance, null) }
    val lateNull = instance::lateNull
    probe("nullDefault") { lateNull.callBy(mapOf(lateNull.parameters.first() to null)) }
    probe("typeBound") { type.members.single { it.name == "genericText" }.call(instance, 1) }
    val multi = type.members.single { it.name == "multipleBounds" }
    probe("typeBoundInterface") { multi.call(instance, "text") }
    probe("typeBoundClass") { multi.call(instance, 1) }
    probe("referenceType") { input.call(instance, 42) }
    probe("castBody") { instance::cast.call(1) }
    probe("nullBody") { instance::nullBody.call() }
    probe("invalidBody") { instance::invalid.call() }
    probe("nestedBody") { instance::nested.call() }
    probe("assertion") { instance::assertion.call() }
    probe("propertyCall") { access.call(instance) }
    probe("propertyGet") { access.get(instance) }
    probe("propertySet") { access.set(instance, 7) }
    probe("getterCall") { access.getter.call(instance) }
    probe("setterCall") { access.setter.call(instance, 7) }
    probe("setterNull") { access.setter.call(instance, null) }
    probe("setterType") { access.setter.call(instance, "bad") }
    probe("readOnlyCall") { readOnly.call(instance) }
    probe("readOnlyGet") { readOnly.get(instance) }
    probe("readOnlyGetter") { readOnly.getter.call(instance) }
    val genericAccess = access as KMutableProperty1<Any?, Any?>
    val genericRead = readOnly as KProperty1<Any?, Any?>
    probe("propertyGetReceiver") { genericAccess.get("bad") }
    probe("propertySetReceiver") { genericAccess.set("bad", 7) }
    probe("propertySetType") { genericAccess.set(instance, "bad") }
    probe("propertySetNull") { genericAccess.set(instance, null) }
    probe("propertySetWidth") { genericAccess.set(instance, 1.toShort()) }
    probe("propertySetNarrow") { genericAccess.set(instance, 1L) }
    probe("propertyReadReceiver") { genericRead.get("bad") }
    probe("propertyReadNull") { genericRead.get(null) }
    probe("asyncCall") { async.callSuspend(instance, "fail") }
    probe("asyncBy") { async.callSuspendBy(receiver) }
    probe("asyncCancel") { async.callSuspend(instance, "cancel") }
    val now = instance::now
    probe("rawMissing") { now.call("text") }
    probe("rawBad") { now.call("text", "oops") }
    probe("rawNull") { now.call("text", null) }
    probe("rawFailure") { async.call(instance, "fail", null) }
    probe("rawBy") { now.callBy(mapOf(now.parameters.first() to "x")) }
    probe("rawByDefault") { now.callBy(emptyMap()) }
    probe("rawByFailure") { async.callBy(receiver) }
    probe("rawSuspending") { instance::requiresContinuation.callBy(emptyMap()) }
    resumeFailure("resumed", IllegalStateException()) { async.callSuspend(instance, "wait") }
    resumeFailure("cancelled", CancellationException()) {
        async.callSuspendBy(receiver + (async.parameters.last() to "wait"))
    }
    probe("typed") { bound(1) }
    probe("typedProperty") { FailingInvoke::access.get(instance) }
    probe("typedConstructor") { ::FailingInvoke.invoke("fail") }
}
