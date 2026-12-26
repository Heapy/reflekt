package cases

import kotlin.reflect.KClass
import kotlin.reflect.full.instanceParameter
import kotlin.reflect.full.memberProperties
import kotlin.reflect.full.declaredMemberFunctions
import kotlin.reflect.jvm.isAccessible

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
