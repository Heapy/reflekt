package cases.construction

import kotlin.reflect.KClass

private val events = mutableListOf<String>()

private fun initialize(fail: Boolean) {
    events += "static"
    check(!fail) { "constructor initializer" }
}

class Positional(val value: Int) {
    companion object { init { initialize(false) } }
    init { events += "body" }
}

class Named(val value: Int) {
    companion object { init { initialize(false) } }
    init { events += "body" }
}

class Typed(val value: Int) {
    companion object { init { initialize(false) } }
    init { events += "body" }
}

class BadPositional(val value: Int) {
    companion object { init { initialize(true) } }
    init { events += "body" }
}

class BadNamed(val value: Int) {
    companion object { init { initialize(true) } }
    init { events += "body" }
}

class BadTyped(val value: Int) {
    companion object { init { initialize(true) } }
    init { events += "body" }
}

// Each route must encounter its own uninitialized class, including the first rejected argument.
private fun exercise(type: KClass<*>, route: Int) {
    events.clear()
    val ctor = type.constructors.single()
    val key = ctor.parameters.single()
    val typed = ctor as Function1<Any?, Any?>
    for (argument in listOf("wrong", 10)) {
        events += "try"
        val result = runCatching {
            when (route % 3) {
                0 -> ctor.call(argument)
                1 -> ctor.callBy(mapOf(key to argument))
                else -> typed(argument)
            }
        }
        val error = result.exceptionOrNull()
        val outcome = if (error == null) "ok" else error.javaClass.simpleName + "/" + error.cause?.javaClass?.simpleName
        println("case initialize $route $argument $outcome $events")
    }
}

fun compareInitialization() {
    val types = listOf(
        Positional::class, Named::class, Typed::class,
        BadPositional::class, BadNamed::class, BadTyped::class,
    )
    types.forEachIndexed { index, type -> exercise(type, index) }
}
