package boundary

import kotlin.reflect.KClass
import kotlin.reflect.KProperty
import kotlin.reflect.full.declaredMembers

private val events = mutableListOf<String>()

enum class Phase {
    COLD, WARM;

    init { events += name }
}

annotation class Flags(val steps: Array<Phase> = [Phase.COLD])
annotation class Owners(val types: Array<KClass<*>>, val labels: Array<String>)

@Flags(steps = [])
class Request

@Owners([String::class, Array<Int>::class], ["name", "age"])
class Response

// The declaration scan remains observable when a broken index omits an entire static category.
private fun declarations(type: KClass<*>) = type.declaredMembers.map {
    val kind = if (it is KProperty<*>) "property" else "function"
    "${it.name}:$kind:${it.visibility}"
}.sorted()

fun main() {
    val before = events.toList()
    val flags = Request::class.annotations.filterIsInstance<Flags>().single()
    val after = events.toList()
    val count = flags.steps.size
    val owners = Response::class.annotations.filterIsInstance<Owners>().single()
    val declared = Owners::class.java.getDeclaredMethod("types")
    val actual = owners.javaClass.getDeclaredMethod("types")
    val result = actual.getReturnType()
    val same = result == declared.getReturnType()
    owners.labels[0] = "changed"
    val labels = owners.labels.contentToString()
    val inventory = declarations(Phase::class)
    val inherited = inheritedMembers(Phase::class)
    println("annotation.abi|$before|$after|$count|${result.name}|$same|$labels|$inventory|$inherited")
}

private fun inheritedMembers(type: KClass<*>) = type.members
    .filter { it.name in setOf("clone", "compareTo", "name", "ordinal", "toString") }
    .map { "${it.name}:${it.visibility}:${it.isFinal}" }.sorted()
