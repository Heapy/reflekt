package boundary

import kotlin.reflect.KClass

private val events = mutableListOf<String>()

enum class Phase {
    COLD, WARM;

    init { events += name }
}

annotation class Flags(val steps: Array<Phase> = [Phase.COLD])
annotation class Owners(val types: Array<KClass<*>>)

@Flags(steps = [])
class Request

@Owners([String::class, Array<Int>::class])
class Response

fun main() {
    val before = events.toList()
    val flags = Request::class.annotations.filterIsInstance<Flags>().single()
    val after = events.toList()
    val count = flags.steps.size
    val owners = Response::class.annotations.filterIsInstance<Owners>().single()
    val declared = Owners::class.java.getDeclaredMethod("types")
    val actual = owners.javaClass.getDeclaredMethod("types")
    val result = actual.returnType
    println("annotation.abi|$before|$after|$count|${result.name}|${result == declared.returnType}")
}
