package cases.staticinit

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

suspend fun compareStaticInitialization() {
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
