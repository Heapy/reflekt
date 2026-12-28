package cases.staticinit

import java.lang.reflect.InvocationTargetException
import kotlin.reflect.KFunction
import kotlin.reflect.KParameter
import kotlin.reflect.full.callSuspend
import kotlin.reflect.full.staticFunctions
import kotlin.reflect.full.staticProperties

private val events = mutableListOf<String>()

fun note(event: String): Int {
    events += event
    return 3
}

fun breakOwner(owner: String): Int {
    note(owner)
    error(owner)
}

enum class BadValues {
    BAD;
    companion object { init { breakOwner("values") } }
}

enum class BadValueOf {
    BAD;
    companion object { init { breakOwner("valueOf") } }
}

enum class BadTypedValueOf {
    BAD;
    companion object { init { breakOwner("typed-valueOf") } }
}

enum class TypedValueOf {
    BAD;
    companion object {
        init { note("typed-enum") }
        @JvmStatic @JvmName("\$reflekt\$initialize")
        fun occupiedName() { error("name collision") }
        @JvmStatic @get:JvmName("access\$\$reflekt\$initialize_")
        val occupiedAccessor: Unit get() = error("getter collision")
    }
}

private fun invokeValueOf(lookup: KFunction<*>, value: Any?) = (lookup as Function1<Any?, *>)(value)

enum class BadEntries {
    BAD;
    companion object { init { breakOwner("entries") } }
}

object BrokenDependency {
    init { breakOwner("dependency") }
}

fun enterBody(cause: Error): Int {
    note("body")
    throw cause
}

fun useDependency() = BrokenDependency

enum class EnumWithEffects {
    BAD;
    companion object { init { note("enum") } }
}

private val bodyRejection = IllegalArgumentException("target", NullPointerException())

class LateConstructor(first: Int = note("ctor-default"), last: Int) {
    companion object { init { note("ctor-owner") } }
    val sum = first + last + note("ctor-body")
    init { if (last == 7) throw bodyRejection }
}

class WideConstructor(a: Int, b: Int, c: Int, d: Int) {
    companion object { init { note("wide-owner") } }
    val sum = a + b + c + d + note("wide-body")
}

class BrokenConstructor(first: Int = note("ctor-default"), last: Int) {
    companion object { init { breakOwner("broken-ctor") } }
    val sum = first + last
}

// Each Order*.kt has a fresh static owner. Binding errors precede initialization, conversion errors follow it.
private fun checkArgumentOrder() {
    fun result(label: String, evaluate: () -> Any?) {
        events.clear()
        val out = runCatching { evaluate() }.fold({ it.toString() }, {
            it.javaClass.simpleName + "/" + it.cause?.javaClass?.simpleName
        })
        println("case static-init " + listOf(label, out, events))
    }
    val enum = EnumWithEffects::class.staticFunctions.single { it.name == "valueOf" }
    val typed = TypedValueOf::class.staticFunctions.single { it.name == "valueOf" }
    val badMap = object : Map<KParameter, Int> by mapOf(::checkInvalid.parameters.single() to 1) {
        override fun get(key: KParameter): Int {
            note("read")
            throw IllegalArgumentException()
        }
    }
    repeat(2) { n ->
        val value = if (n == 0) "bad" else 7
        result("wrong-count") { ::checkInvalid.call(4, value) }
        result("required") { ::checkInvalid.callBy(emptyMap()) }
        result("map") { ::checkInvalid.callBy(badMap) }
        result("broken") { ::checkInvalid.call(value) }
        result("checked") { ::checked.call(value) }
        result("ordinary") { ::normal.call(0, value) }
        result("long") { ::longCall.call(0, 0, 2, value) }
        result("named") {
            val fn = ::namedCall
            fn.callBy(mapOf(fn.parameters[0] to 0, fn.parameters[1] to value))
        }
        result("explicit") {
            val fn = ::explicit
            fn.callBy(mapOf(fn.parameters[0] to 0, fn.parameters[1] to value))
        }
        result("raw-suspend") { ::rawSuspend.call(if (n == 0) 7 else null) }
        result("typed-enum") { invokeValueOf(typed, if (n == 0) 7 else "BAD") }
        result("enum") { enum.call(if (n == 0) 7 else "BAD") }
    }
    for (fn in listOf<KFunction<*>>(::lateHealthy, ::lateBroken, ::latePart, ::earlyHealthy, ::lateWide)) {
        val parameter = fn.parameters.single { it.name == "last" }
        for (arg in listOf("bad", null, 6, "again")) {
            result("${fn.name} $arg") { fn.callBy(mapOf(parameter to arg)) }
        }
    }
    for (arg in listOf(null, "bad", 4, "again")) {
        result("ctor-default $arg") {
            ::LateConstructor.callBy(mapOf(::LateConstructor.parameters.last() to arg)).sum
        }
        result("ctor-wide $arg") { ::WideConstructor.call(1, 2, 3, arg).sum }
        result("ctor-broken $arg") {
            ::BrokenConstructor.callBy(mapOf(::BrokenConstructor.parameters.last() to arg)).sum
        }
    }
    events.clear()
    val failure = runCatching { ::LateConstructor.callBy(mapOf(::LateConstructor.parameters.last() to 7)) }.exceptionOrNull()
    check(failure is InvocationTargetException && failure.cause === bodyRejection)
    check(events == listOf("ctor-default", "ctor-body"))
}

suspend fun compareStaticInitialization() {
    checkArgumentOrder()

    suspend fun fail(name: String, action: suspend () -> Any?) {
        repeat(2) { attempt ->
            events.clear()
            val error = runCatching { action() }.exceptionOrNull()
            // Full 2.4 treats the static entries getter as an instance method.
            val label = if (name == "entries") "enum entries init" else "case static-init $name"
            println("$label $attempt " + listOf(error?.javaClass?.simpleName, error?.cause?.javaClass?.simpleName, events))
        }
    }

    fail("top") {
        val ref = ::brokenTop
        note("reference")
        ref.call(note("argument"))
    }
    fail("property") { ::config.call() }
    fail("setter") { ::config.setter.call(note("value")) }
    fail("default") { ::brokenDefault.callBy(emptyMap()) }
    fail("healthy") { ::defaultThrows.callBy(emptyMap()) }
    fail("inline") { ::brokenInline.call({ note("inline-body") }) }
    fail("part") { ::brokenPart.call(0) }
    fail("part-default") { ::brokenPart.callBy(emptyMap()) }
    fail("suspend") { ::brokenSuspend.callSuspend() }
    fail("missing-continuation") { ::brokenContinuation.call() }
    fail("continuation") { ::brokenContinuation.call("bad") }
    fail("typed-valueOf") {
        val lookup = BadTypedValueOf::class.staticFunctions.single { it.name == "valueOf" }
        invokeValueOf(lookup, 7)
    }
    fail("values") { BadValues::class.staticFunctions.single { it.name == "values" }.call() }
    fail("valueOf") { BadValueOf::class.staticFunctions.single { it.name == "valueOf" }.call("BAD") }
    fail("entries") { BadEntries::class.staticProperties.single { it.name == "entries" }.call() }
    fail("early") {
        runCatching { brokenEarly(0) }
        val ref = ::brokenEarly
        note("reference")
        ref.call(note("argument"))
    }
    fail("body") { ::enterBody.call(ExceptionInInitializerError()) }
    fail("dependency") { ::useDependency.call() }
}
