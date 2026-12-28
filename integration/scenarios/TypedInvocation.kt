package cases

import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.intrinsics.COROUTINE_SUSPENDED
import kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn
import kotlin.jvm.functions.FunctionN
import kotlin.reflect.KCallable
import kotlin.reflect.KClass
import kotlin.reflect.KFunction
import kotlin.reflect.full.declaredMemberFunctions
import kotlin.reflect.full.memberFunctions
import kotlin.reflect.full.primaryConstructor
import kotlin.reflect.jvm.isAccessible

private var calls = 0
private var cause: Throwable = IllegalStateException()
private var pending: Continuation<Int>? = null

private fun raise(): Nothing {
    calls++
    throw cause
}

open class TypedRoot
open class TypedTarget : TypedRoot() {
    override fun hashCode(): Int = raise()
    override fun equals(other: Any?): Boolean = raise()
    override fun toString(): String = raise()
    fun zero(): Int = raise()
    fun one(n: Int = 0): Int = raise()
    fun text(s: String): Int = raise()
    fun two(n: Int, s: String): Int = raise()
    fun action() { calls++ }
    fun increment(value: Long): Long = value + 1
    fun identity(value: String?): String? = value
    suspend fun immediate(): Int = raise()
    suspend fun delayed(): Int = suspendCoroutineUninterceptedOrReturn {
        calls++
        pending = it
        COROUTINE_SUSPENDED
    }
}
class TypedChild : TypedTarget()
class TypedEmpty { init { raise() } }
class TypedUnary(n: Int) { init { raise() } }
class TypedBinary(n: Int, s: String) { init { raise() } }

class TypedOuter {
    inner class Leaf { init { calls++ } }
    inner class Failing { init { raise() } }
}

object TypedObject {
    @JvmStatic fun staticSite() { calls++ }
    fun instanceSite() { calls++ }
}

class TypedPrivate private constructor() { init { raise() } }

class WideConstructor(
    a: Int, b: Int, c: Int, d: Int, e: Int, f: Int, g: Int, h: Int, i: Int, j: Int, k: Int, l: Int,
    m: Int, n: Int, o: Int, p: Int, q: Int, r: Int, s: Int, t: Int, u: Int, v: Int, w: Int,
) { init { calls++ } }

class WideReceiver {
    fun wide(
        a: Int, b: Int, c: Int, d: Int, e: Int, f: Int, g: Int, h: Int, i: Int, j: Int, k: Int,
        l: Int, m: Int, n: Int, o: Int, p: Int, q: Int, r: Int, s: Int, t: Int, u: Int, v: Int,
    ) { calls++ }
}

open class TypedRestricted {
    private fun hidden(): Int = raise()
    protected fun semi(value: Int): Int = raise()
    internal fun module(a: Int, b: Int): Int = raise()
    private suspend fun suspended(): Int = raise()
}

fun typedTopLevel(n: Int): Int = raise()

private class UserFunction : KFunction<Int> by TypedTarget::zero, Function1<TypedTarget, Int> {
    override fun invoke(target: TypedTarget): Int = raise()
}

private inline fun observe(label: String, block: () -> Any?) {
    calls = 0
    val error = runCatching { block() }.exceptionOrNull()
    val result = listOf(error?.javaClass?.simpleName, error === cause, error?.cause === cause, calls)
    println("case typed-invoke " + label + " " + result)
}

private fun invoke(fn: KCallable<*>, vararg args: Any?): Any? = when (args.size) {
    0 -> (fn as Function0<*>)()
    1 -> (fn as Function1<Any?, *>)(args[0])
    2 -> (fn as Function2<Any?, Any?, *>)(args[0], args[1])
    else -> (fn as Function3<Any?, Any?, Any?, *>)(args[0], args[1], args[2])
}

private fun reflected(label: String, fn: KCallable<*>, vararg args: Any?) {
    observe("$label.invoke") { invoke(fn, *args) }
    observe("$label.call") { fn.call(*args) }
    observe("$label.callBy") { fn.callBy(fn.parameters.zip(args).toMap()) }
}

private fun members(owner: String, type: KClass<*>, target: TypedTarget) {
    val members = type.memberFunctions
    fun method(name: String) = members.single { it.name == name }
    reflected("$owner.hash", method("hashCode"), target)
    reflected("$owner.text", method("toString"), target)
    reflected("$owner.equals", method("equals"), target, null)
    if (owner == "root") return
    reflected("$owner.zero", method("zero"), target)
    reflected("$owner.default", method("one"), target, 1)
    reflected("$owner.reference", method("text"), target, "arg")
    reflected("$owner.two", method("two"), target, 1, "arg")
    observe("$owner.nullReceiver") { invoke(method("zero"), null) }
    observe("$owner.wrongReceiver") { invoke(method("zero"), 42) }
    observe("$owner.wrongPrimitive") { invoke(method("one"), target, "wrong") }
    observe("$owner.wrongReference") { invoke(method("text"), target, 123) }
    observe("$owner.widened") { invoke(method("one"), target, 1.toByte()) }
    val completion = Continuation<Int>(EmptyCoroutineContext) { result ->
        result.exceptionOrNull()?.let { throw it }
    }
    observe("$owner.immediate") { invoke(method("immediate"), target, completion) }
    observe("$owner.delayed") {
        check(invoke(method("delayed"), target, completion) === COROUTINE_SUSPENDED)
        val continuation = checkNotNull(pending)
        pending = null
        check(continuation === completion)
        continuation.resumeWith(Result.failure(cause))
    }
}

private fun constructor(type: KClass<*>) = type.constructors.single()

private fun compareWide(owner: KClass<*>, type: KClass<*>) {
    val args = Array<Any?>(23) { it }
    fun compare(label: String, fn: KCallable<*>) {
        calls = 0
        val error = runCatching { (fn as FunctionN<*>).invoke(*args) }.exceptionOrNull()
        val direct = calls
        calls = 0
        fn.call(*args)
        val positional = calls
        calls = 0
        fn.callBy(fn.parameters.zip(args).toMap())
        println("case typed-wide $label " + listOf(error?.javaClass?.simpleName, direct, positional, calls))
    }
    compare("ordinary.ctor", ::WideConstructor)
    compare("literal.ctor", WideConstructor::class.constructors.single())
    compare("literal.primary", checkNotNull(WideConstructor::class.primaryConstructor))
    compare("indexed.ctor", constructor(type))
    compare("indexed.primary", checkNotNull(type.primaryConstructor))
    args[0] = WideReceiver()
    compare("ordinary.method", WideReceiver::wide)
    compare("literal.method", WideReceiver::class.memberFunctions.single { it.name == "wide" })
    compare("indexed.method", owner.memberFunctions.single { it.name == "wide" })
}

private fun compareGrants(type: KClass<*>, target: TypedRestricted) {
    val functions = type.declaredMemberFunctions
    fun method(name: String) = functions.single { it.name == name }
    fun compare(label: String, fn: KCallable<*>, vararg args: Any?) {
        for (access in listOf(false, true, false)) {
            fn.isAccessible = access
            calls = 0
            val expected = checkNotNull(runCatching { fn.call(*args) }.exceptionOrNull())
            val expectedCalls = calls
            calls = 0
            val direct = checkNotNull(runCatching { invoke(fn, *args) }.exceptionOrNull())
            val same = expected.javaClass == direct.javaClass && expectedCalls == calls &&
                expected.cause?.javaClass == direct.cause?.javaClass
            val entered = direct.cause === cause
            println("case typed-grant $label $access $same $entered $calls")
            if (!entered) println("typed-denied $label " + direct.javaClass.simpleName)
        }
    }
    compare("ctor", constructor(TypedPrivate::class))
    compare("private", method("hidden"), target)
    compare("protected", method("semi"), target, 1)
    compare("internal", method("module"), target, 1, 2)
    compare("suspend", method("suspended"), target, Continuation<Int>(EmptyCoroutineContext) {})
}

private fun compareReceivers(type: KClass<*>) {
    val methods = type.memberFunctions
    val static = methods.single { it.name == "staticSite" }
    reflected("inner.null", constructor(TypedOuter.Leaf::class), null)
    reflected("inner.fail", TypedOuter.Failing::class.constructors.single(), null)
    reflected("inner.wrong", constructor(TypedOuter.Leaf::class), "wrong")
    reflected("object.null", static, null)
    reflected("object.wrong", static, "wrong")
    reflected("instance.null", methods.single { it.name == "instanceSite" }, null)
}

private fun returnValues(type: KClass<*>, target: TypedTarget) {
    val functions = type.memberFunctions
    fun method(name: String) = functions.single { it.name == name }
    calls = 0
    val values = listOf(
        invoke(method("action"), target) === Unit, calls, invoke(method("increment"), target, 41),
        invoke(method("identity"), target, null), invoke(method("identity"), target, "result"),
    )
    println("case typed-results " + values)
}

fun compareTypedInvocation() {
    val target = TypedTarget()
    returnValues(TypedTarget::class, target)
    compareReceivers(TypedObject::class)
    compareGrants(TypedRestricted::class, TypedRestricted())
    compareWide(WideReceiver::class, WideConstructor::class)
    val wrapped = checkNotNull(runCatching { TypedTarget::zero.call(target) }.exceptionOrNull())
    for (failure in listOf(IllegalStateException(), IllegalArgumentException(), ClassCastException(),
        NullPointerException(), wrapped)) {
        cause = failure
        members("root", TypedRoot::class, target)
        members("declared", TypedTarget::class, target)
        members("inherited", TypedChild::class, TypedChild())
        reflected("literal", TypedTarget::class.memberFunctions.single { it.name == "zero" }, target)
        reflected("empty", TypedEmpty::class.constructors.single())
        reflected("unary", TypedUnary::class.constructors.single(), 1)
        reflected("binary", TypedBinary::class.constructors.single(), 1, "arg")
        reflected("indexed.empty", constructor(TypedEmpty::class))
        reflected("indexed.unary", constructor(TypedUnary::class), 1)
        reflected("indexed.binary", constructor(TypedBinary::class), 1, "arg")
        val topLevel: Function1<Int, Int> = ::typedTopLevel
        val unbound: Function1<TypedTarget, Int> = TypedTarget::zero
        val bound: Function0<Int> = target::zero
        val constructor: Function1<Int, TypedUnary> = ::TypedUnary
        observe("ordinary.topLevel") { topLevel(0) }
        observe("ordinary.unbound") { unbound(target) }
        observe("ordinary.bound") { bound() }
        observe("ordinary.ctor") { constructor(0) }
        observe("ordinary.user") { invoke(UserFunction(), target) }
        observe("ordinary.call") { TypedTarget::zero.call(target) }
    }
}
