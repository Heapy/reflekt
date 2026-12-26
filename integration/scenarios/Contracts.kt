package cases

import kotlin.reflect.KClass
import kotlin.reflect.full.instanceParameter
import kotlin.reflect.full.memberProperties
import kotlin.reflect.full.declaredMemberFunctions
import kotlin.reflect.jvm.isAccessible
import kotlin.reflect.full.declaredMembers
import kotlin.reflect.full.functions
import kotlin.reflect.full.memberFunctions
import kotlin.reflect.full.staticFunctions
import kotlin.reflect.full.staticProperties

enum class Shade { LIGHT, DARK }

class Contract(val id: Int) {
    var count = id
        private set
    private fun hidden() = count

    fun apply(first: Int, second: Int = id + first) = first to second
    fun overload(arg: Int) = arg
    fun overload(arg: String) = arg
}

/** Reflective selection must finish before call arguments are evaluated. */
fun compareContracts(source: KClass<Contract>) {
    fun statics(owner: KClass<*>) =
        owner.staticFunctions.map { it.name }.sorted() to owner.staticProperties.map { it.name }.sorted()
    println("case statics " + listOf(statics(source), statics(Shade::class)))
    val enum = Shade::class
    val values = enum.staticFunctions.single { it.name == "values" }
    val valueOf = enum.staticFunctions.single { it.name == "valueOf" }
    val entries = enum.staticProperties.single { it.name == "entries" }
    println("case enum " + listOf((values.call() as Array<*>).toList(), valueOf.call("DARK"),
        valueOf.parameters.map { it.name }))
    // Kotlin 2.4.21 Full treats the static getter as an instance method. Assert its exact result separately.
    println("enum entries " + runCatching { entries.call() }.fold({ it.toString() }, { it::class.simpleName }))
    println("case enumMembers " + listOf(enum.members, enum.declaredMembers, enum.functions,
        enum.memberFunctions, enum.memberProperties).map { collection -> collection.map { it.name }.sorted() })
    val cleanup = enum.members.single { it.name == "finalize" }
    val restricted = runCatching { cleanup.isAccessible = true }
    println("case enumProtected " + listOf(restricted.exceptionOrNull()?.let { it::class.simpleName }, cleanup.isAccessible))
    val first = source.memberProperties.single { it.name == "count" }
    val second = source.memberProperties.single { it.name == "count" }
    val hidden = source.declaredMemberFunctions.single { it.name == "hidden" }
    val hiddenAgain = source.declaredMemberFunctions.single { it.name == "hidden" }
    val directReference = Contract::count
    println("case identity " + listOf(first == second, directReference == first, first == directReference,
        directReference in source.memberProperties, first.hashCode() == directReference.hashCode(),
        hidden == hiddenAgain, setOf(hidden, hiddenAgain).size, mapOf(first to 1)[second]))
    val id = source.memberProperties.single { it.name == "id" }
    val before = id.isAccessible
    id.isAccessible = true
    val enabled = id.isAccessible
    id.isAccessible = false
    println("case publicAccess " + listOf(before, enabled, id.isAccessible, id.call(Contract(8))))

    val trace = mutableListOf<String>()
    fun type() = source.also { trace += "type" }
    fun input() = 3.also { trace += "argument" }
    val receiver = type().constructors.single().call(input())
    val method = type().members.single { it.name == "apply" }
    val defaults = method.callBy(mapOf(method.instanceParameter!! to receiver, method.parameters[1] to input()))
    val direct = type().members.single { it.name == "apply" }.call(receiver, input(), input())
    fun failure(block: () -> Any?): String? = runCatching(block).exceptionOrNull()?.let { it::class.simpleName }
    val errors = listOf(
        failure { type().members.single { it.name == "missing" }.call(input()) },
        failure { type().members.single { it.name == "overload" }.call(input()) },
        failure { method.callBy(emptyMap()) },
        failure { method.call(receiver) },
        failure { method.call(receiver, 1, 2, 3) },
        failure { type().constructors.single().call() },
    )
    var tested = 0
    type().members.single { tested++; it.name == "id" }
    println("case evaluation " + listOf(defaults, direct, trace, errors, tested == source.members.size))
}
