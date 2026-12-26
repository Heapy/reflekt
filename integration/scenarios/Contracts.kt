package cases

import kotlin.reflect.KClass
import kotlin.reflect.full.instanceParameter

class Contract(val id: Int) {
    fun apply(first: Int, second: Int = id + first) = first to second
    fun overload(arg: Int) = arg
    fun overload(arg: String) = arg
}

/** Reflective selection must finish before call arguments are evaluated. */
fun compareContracts(source: KClass<Contract>) {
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
