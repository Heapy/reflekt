package cases

import java.util.concurrent.CancellationException
import kotlin.coroutines.*
import kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn
import kotlin.reflect.KClass
import kotlin.reflect.KMutableProperty1
import kotlin.reflect.KParameter
import kotlin.reflect.KProperty1
import kotlin.reflect.full.*
import kotlin.reflect.jvm.isAccessible

private val events = mutableListOf<String>()
private var pending: Continuation<String>? = null

@JvmName("inspectJvm")
suspend fun inspectTop(expected: Any?): Boolean = suspendCoroutineUninterceptedOrReturn { it === expected }

open class SuspendBase<T> {
    suspend fun echo(value: T): T = value
    suspend fun failErased(value: T): T {
        events += "erased"
        throw ClassCastException()
    }
    fun plain(value: T): T = value
    fun failPlain(value: T): T {
        events += "plain"
        throw IllegalArgumentException()
    }
}

class StringSuspend : SuspendBase<String>()

open class AnyBase
class InheritsAny : AnyBase()
open class OverridesAny : AnyBase() {
    override fun toString() = "custom"
    override fun hashCode() = 23
    override fun equals(other: Any?) = other is OverridesAny
}
class InheritsOverride : OverridesAny()
class ThrowsAny : AnyBase() {
    override fun toString(): String = throw ClassCastException()
    override fun hashCode(): Int = throw IllegalArgumentException()
    override fun equals(other: Any?): Boolean = throw NullPointerException()
}

object StaticTarget {
    @JvmStatic fun plain(value: String = "default"): String = value.also { events += "plain" }
    @JvmStatic suspend fun async(value: String = "default"): String = value.also { events += "async" }
    @JvmStatic fun basic(value: String): String = value.also { events += "basic" }
    fun ordinary(value: String = "default"): String = value.also { events += "ordinary" }
}

open class SuspendMask {
    open suspend fun word(
        p0: Int, p1: Int, p2: Int, p3: Int, p4: Int, p5: Int, p6: Int, p7: Int,
        p8: Int, p9: Int, p10: Int, p11: Int, p12: Int, p13: Int, p14: Int, p15: Int,
        p16: Int, p17: Int, p18: Int, p19: Int, p20: Int, p21: Int, p22: Int, p23: Int,
        p24: Int, p25: Int, p26: Int, p27: Int, p28: Int, p29: Int, p30: Int, p31: Int = 7,
    ): Int = p31

    context(seed: Int)
    suspend fun String.withContext(
        p1: Int, p2: Int, p3: Int, p4: Int, p5: Int, p6: Int, p7: Int, p8: Int,
        p9: Int, p10: Int, p11: Int, p12: Int, p13: Int, p14: Int, p15: Int, p16: Int,
        p17: Int, p18: Int, p19: Int, p20: Int, p21: Int, p22: Int, p23: Int, p24: Int,
        p25: Int, p26: Int, p27: Int, p28: Int, p29: Int, p30: Int, p31: Int = seed + p30,
    ): Int = length + p31
}

class InheritedMask : SuspendMask()

// Full counts the continuation toward default masks on both supported versions.
private suspend fun compareSuspendMasks() {
    val outcomes = mutableListOf<String>()
    for (receiver in listOf(SuspendMask(), InheritedMask())) {
        for (name in listOf("word", "withContext")) {
            val method = receiver::class.members.single { it.name == name }
            val required = if (name == "word") method.parameters.filterNot { it.isOptional } else method.parameters.dropLast(1)
            val supplied = required.associateWith {
                when {
                    it.index == 0 -> receiver
                    name == "word" -> 0
                    it.index == 1 -> 5
                    it.index == 2 -> "row"
                    else -> it.index - 2
                }
            }
            val results = listOf(runCatching { method.callBy(supplied) }, runCatching { method.callSuspendBy(supplied) })
            outcomes += results.map { result -> result.fold({ it.toString() }, { it.javaClass.simpleName }) }
        }
    }
    println("suspend masks $outcomes")
}

private fun failure(event: String): Nothing {
    events += event
    throw IllegalStateException(event, UnsupportedOperationException("cause"))
}

open class FailureParent {
    open suspend fun inheritedInspect(expected: Any? = null): Boolean = suspendCoroutineUninterceptedOrReturn { it === expected }
    open fun inherited(value: String = failure("base")) = value
    open fun inheritedWide(a: String = failure("baseWide"), b: Int = 1, c: Int = 2, d: Int = 3) = a + b + c + d
    open suspend fun inheritedAsync(a: String = failure("baseAsync"), b: Int = 1, c: Int = 2, d: Int = 3) = a + b + c + d
}

class FailingInvoke(val name: String = failure("defaultCtor")) : FailureParent() {
    inner class Nested(val text: String = "default") {
        init {
            events += "inner"
            if (text == "fail") throw IllegalArgumentException()
        }
    }
    inner class Listed(val values: List<String>)
    init { if (name == "fail") failure("constructor") }
    override fun inherited(value: String) = value
    override fun inheritedWide(a: String, b: Int, c: Int, d: Int) = nested()
    override suspend fun inheritedAsync(a: String, b: Int, c: Int, d: Int) = async(a)
    override suspend fun inheritedInspect(expected: Any?): Boolean = suspendCoroutineUninterceptedOrReturn { it === expected }
    private suspend fun hiddenInspect(expected: Any?): Boolean = suspendCoroutineUninterceptedOrReturn { it === expected }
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
    suspend inline fun inlineTarget(value: String) = value
    suspend fun inspecting(expected: Any? = null): Boolean = suspendCoroutineUninterceptedOrReturn { it === expected }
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

object AccessObject {
    @JvmStatic private fun hidden(value: Int): Int = value.also { events += "static" }
}

class AccessTarget() {
    private var secret = 0
        get() = field.also { events += "getter" }
        set(value) { events += "setter"; field = value }

    private constructor(n: Int) : this() { events += "ctor" }

    private fun locked(start: Int = 7.also { events += "default" }, end: Int): Int {
        events += "method"
        if (end < 0) throw IllegalAccessException("target")
        return start + end
    }

    protected suspend fun postponed(n: Int): Int {
        events += "suspend"
        if (n < 0) throw IllegalArgumentException("target")
        return suspendCoroutine { continuation -> continuation.resume(n) }
    }
}

private inline fun priority(name: String, block: () -> Any?) {
    val outcome = runCatching(block)
    val error = outcome.exceptionOrNull()
    // Full wraps access denial. Compare the cause without unwrapping target exceptions.
    if (error?.javaClass?.name == "kotlin.reflect.full.IllegalCallableAccessException") {
        val cause = error.cause
        check(cause is IllegalAccessException)
        result(name, Result.failure(cause))
    } else result(name, outcome)
}

private suspend fun accessPriority() {
    val type = AccessTarget::class
    val owner = AccessTarget()
    val property = type.members.single { it.name == "secret" } as KMutableProperty1<*, *>
    val static = AccessObject::class.members.single { it.name == "hidden" }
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
        priority("$key.tooFew") { fn.call(owner, 1) }
        priority("$key.tooMany") { fn.call(owner, 1, 2, 3) }
        priority("$key.missingReceiver") { fn.callBy(emptyMap()) }
        priority("$key.missingRequired") { fn.callBy(mapOf(receiver to owner)) }
        priority("$key.badType") { fn.call(owner, 1, "bad") }
        priority("$key.badOwner") { fn.call("bad", 1, 2) }
        priority("$key.nullOwner") { fn.call(null, 1, 2) }
        if (phase == 2) {
            // Both native libraries leave the synthetic default stub accessible after revocation.
            val bad = runCatching { fn.callBy(mapOf(receiver to owner, value to "bad")) }
            val good = runCatching { fn.callBy(mapOf(receiver to owner, value to 2)) }
            val outcomes = listOf(
                bad.exceptionOrNull()?.javaClass?.simpleName,
                good.exceptionOrNull()?.javaClass?.simpleName ?: good.getOrNull(),
                events,
            )
            println("revoked defaults $outcomes")
            events.clear()
        } else {
            priority("$key.badDefault") { fn.callBy(mapOf(receiver to owner, value to "bad")) }
            priority("$key.default") { fn.callBy(mapOf(receiver to owner, value to 2)) }
        }
        priority("$key.target") { fn.call(owner, 1, -1) }
        priority("$key.staticNull") { static.call(null, 1) }
        priority("$key.staticBad") { static.call("bad", 1) }
        priority("$key.staticBy") { static.callBy(static.parameters.zip(listOf("bad", 1)).toMap()) }
        priority("$key.static") { static.call(AccessObject, 1) }
        priority("$key.getterFew") { property.getter.call() }
        priority("$key.getter") { property.getter.call(owner) }
        priority("$key.setterFew") { property.setter.call(owner) }
        priority("$key.setterBy") { property.setter.callBy(emptyMap()) }
        priority("$key.setter") { property.setter.call(owner, 5) }
        priority("$key.ctorFew") { ctor.call() }
        priority("$key.ctorBy") { ctor.callBy(emptyMap()) }
        priority("$key.ctor") { ctor.call(1) is AccessTarget }
        priority("$key.rawFew") { async.call(owner, 1) }
        priority("$key.rawContinuation") { async.call(owner, 1, "bad") }
        priority("$key.suspendFew") { async.callSuspend(owner) }
        priority("$key.suspendBad") { async.callSuspend(owner, "bad") }
        priority("$key.suspend") { async.callSuspend(owner, 1) }
        priority("$key.suspendTarget") { async.callSuspend(owner, -1) }
        priority("$key.suspendMissing") { async.callSuspendBy(mapOf(async.parameters.first() to owner)) }
        priority("$key.suspendBy") { async.callSuspendBy(async.parameters.zip(listOf(owner, 1)).toMap()) }
        val supplied = mapOf(receiver to owner, fn.parameters[1] to 5, value to 2)
        val failing = object : Map<KParameter, Any?> by supplied {
            override fun get(key: KParameter): Any? {
                events += "read"
                throw IllegalStateException("binding")
            }
        }
        priority("$key.bindingError") { fn.callBy(failing) }
        val editing = object : Map<KParameter, Any?> by supplied {
            override fun get(key: KParameter): Any? {
                events += "read"
                if (key == value) fn.isAccessible = phase != 1
                return supplied[key]
            }
        }
        priority("$key.whileBinding") { fn.callBy(editing) }
    }
}

@Suppress("UNCHECKED_CAST")
suspend fun invocationErrors(type: KClass<FailingInvoke> = FailingInvoke::class) {
    accessPriority()
    compareSuspendMasks()
    val owners = listOf(AnyBase::class, InheritsAny::class, SuspendBase::class, OverridesAny::class, InheritsOverride::class, ThrowsAny::class)
    for (owner in owners) {
        for (name in listOf("toString", "hashCode", "equals")) {
            val fn = owner.members.single { it.name == name }
            val key = "${owner.simpleName}.$name"
            for (receiver in listOf("other", OverridesAny(), ThrowsAny(), null)) {
                val label = "$key.${receiver?.javaClass?.simpleName}"
                val args = if (name == "equals") arrayOf(receiver, "other") else arrayOf(receiver)
                probe("$label.call") { fn.call(*args) }
                probe("$label.by") { fn.callBy(fn.parameters.zip(args).toMap()) }
                probe("$label.invoke") {
                    if (name == "equals") (fn as (Any?, Any?) -> Any?)(receiver, "other")
                    else (fn as (Any?) -> Any?)(receiver)
                }
            }
        }
    }
    probe("any.call") { AnyBase::toString.call("other") }
    probe("any.typed") { (AnyBase::toString as (Any?) -> String).invoke("other") }
    probe("any.callThrows") { AnyBase::toString.call(ThrowsAny()) }
    probe("any.typedThrows") { AnyBase::toString.invoke(ThrowsAny()) }
    probe("any.selected") { InheritsAny::class.members.single { it.name == "toString" }.call("other") }
    probe("any.selectedOverride") { InheritsOverride::class.members.single { it.name == "toString" }.call(OverridesAny()) }
    probe("any.by") { AnyBase::toString.callBy(mapOf(AnyBase::toString.parameters.single() to "other")) }
    probe("any.overrideCall") { ThrowsAny::toString.call(ThrowsAny()) }
    probe("any.overrideTyped") { ThrowsAny::toString.invoke(ThrowsAny()) }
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
    val nested = FailingInvoke.Nested::class.constructors.single()
    probe("innerNull") { nested.call(null, "fail") }
    probe("innerValid") { nested.call(instance, "fail") }
    probe("innerValue") { nested.call(instance, "ok").text }
    probe("innerDefault") { nested.callBy(mapOf(nested.parameters.first() to instance)).text }
    val listed = FailingInvoke.Listed::class.constructors.single()
    probe("innerGeneric") { listed.call(instance, listOf("entry")).values }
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
    probe("wideNamed") { wide.callBy(wide.parameters.zip(listOf("a", 1, 2, 3)).toMap()) }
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
    probe("rawInline") { instance::inlineTarget.call("text", null) }
    val generic = StringSuspend::class.members.single { it.name == "echo" }
    probe("rawGeneric") { generic.call(StringSuspend(), "text", null) }
    probe("rawErased") { generic.call(StringSuspend(), 42, null) }
    val genericFailure = StringSuspend::class.members.single { it.name == "failErased" }
    probe("rawErasedFailure") { genericFailure.call(StringSuspend(), 42, null) }
    probe("rawErasedOwner") { genericFailure.call(SuspendBase<Int>(), "ok", null) }
    probe("rawErasedBadOwner") { genericFailure.call("bad", "ok", null) }
    val plain = StringSuspend::class.members.single { it.name == "plain" }
    probe("plainErased") { plain.call(StringSuspend(), 42) }
    val plainFailure = StringSuspend::class.members.single { it.name == "failPlain" }
    probe("plainErasedFailure") { plainFailure.call(StringSuspend(), 42) }
    probe("plainErasedOwner") { plainFailure.call(SuspendBase<Int>(), "ok") }
    for (name in listOf("plain", "async", "basic", "ordinary")) {
        val fn = StaticTarget::class.members.single { it.name == name }
        probe("$name.staticNull") { fn.callSuspend(null, "value") }
        probe("$name.staticOwner") { fn.callSuspend(StaticTarget, "value") }
        probe("$name.staticWrong") { fn.callSuspend("bad", "value") }
        probe("$name.staticNullBy") { fn.callSuspendBy(mapOf(fn.parameters.first() to null)) }
    }
    probe("rawFailure") { async.call(instance, "fail", null) }
    probe("rawBy") { now.callBy(mapOf(now.parameters.first() to "x")) }
    probe("rawByDefault") { now.callBy(emptyMap()) }
    probe("rawByFailure") { async.callBy(receiver) }
    probe("rawSuspending") { instance::requiresContinuation.callBy(emptyMap()) }
    val completion = Continuation<Boolean>(EmptyCoroutineContext) { error("unexpected resume") }
    probe("rawIdentity") { instance::inspecting.call(completion, completion) }
    probe("rawIntrinsic") { instance::inspecting.call(null, null) }
    probe("rawIntrinsicBy") { instance::inspecting.callBy(emptyMap()) }
    probe("rawTop") { ::inspectTop.call(completion, completion) }
    probe("rawInherited") { instance::inheritedInspect.call(completion, completion) }
    val selected = type.members.single { it.name == "inheritedInspect" }
    probe("rawOverrideOwner") { selected.call(FailureParent(), completion, completion) }
    probe("rawDefaultOwner") { selected.callBy(mapOf(selected.parameters.first() to FailureParent())) }
    probe("rawInheritedBy") { instance::inheritedInspect.callBy(emptyMap()) }
    probe("rawWideBy") { inheritedAsync.callBy(emptyMap()) }
    val hidden = type.members.single { it.name == "hiddenInspect" }
    hidden.isAccessible = true
    probe("rawPrivate") { hidden.call(instance, completion, completion) }
    probe("rawPrivateNull") { hidden.call(instance, null, null) }
    hidden.isAccessible = false
    resumeFailure("resumed", IllegalStateException()) { async.callSuspend(instance, "wait") }
    resumeFailure("cancelled", CancellationException()) {
        async.callSuspendBy(receiver + (async.parameters.last() to "wait"))
    }
    probe("typed") { bound(1) }
    probe("typedProperty") { FailingInvoke::access.get(instance) }
    probe("typedConstructor") { ::FailingInvoke.invoke("fail") }
}
