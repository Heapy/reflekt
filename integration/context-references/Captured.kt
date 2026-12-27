@file:OptIn(ExperimentalContextParameters::class)

package cases

import kotlin.reflect.*
import kotlin.reflect.full.*

context(who: String, n: Int)
fun fromContext(left: String = who) = left + n

context(who: String)
fun String.fromExtension(left: String = who) = this + left

suspend fun compareCaptured() {
    val subject = ContextOwner()
    fun local() = 0
    val sample = AccessorProbe()
    val inherited = InheritedContext::class.members.single { it.name == "render" }
    val secret = AccessorProbe::class.members.single { it.name == "secret" } as KMutableProperty<*>
    var count = 0
    fun inspect(fn: KCallable<*>) = runCatching {
        val owner = fn.also { count++ }.container
        when (owner) { null -> "local"; is KClass<*> -> owner.qualifiedName; else -> "package" }
    }.getOrElse { it.javaClass.name }
    val property = sample::editable
    val owners = listOf<KCallable<*>>(
        ::local, ::compareCaptured, ::AccessorProbe, AccessorProbe::editable, property,
        property.getter, property.setter, sample::visible, AccessorProbe::visible,
        inherited, secret, secret.getter, secret.setter,
    )
    println("case owners " + owners.map(::inspect))
    check(count == owners.size)
    fun safe(f: () -> Any?) = runCatching { f().toString() }.getOrElse { it.javaClass.simpleName }
    with("bound") {
        with(7) {
            val top: KCallable<*> = ::fromContext
            val bound: KCallable<*> = subject::greet
            val open: KCallable<*> = ContextOwner::greet
            val another: KCallable<*> = subject::greet
            val different: KCallable<*> = with(8) { subject::greet }
            val delayed: KCallable<*> = subject::delayed
            val description: KProperty<*> = ContextOwner::description
            val value: KProperty<*> = subject::description
            println("case boundContextProperty " + listOf(
                inspect(description), inspect(value),
                description.parameters.map { it.kind }, value.parameters.map { it.kind },
                description.contextParameters.map { it.name }, value.contextParameters.map { it.name },
                safe { description.call(subject) }, safe { value.call() }, safe { value.getter.call() },
            ))
            println("case captured parameters " + listOf(
                bound.parameters == another.parameters, bound.parameters == different.parameters,
                bound.callBy(mapOf(another.valueParameters.single() to "same")),
                different.callBy(emptyMap()), delayed.callSuspendBy(emptyMap()),
            ))
            val ext: KCallable<*> = "left"::fromExtension
            val reference: KCallable<*> = String::fromExtension
            for ((i, member) in listOf(top, bound, open, ext, reference).withIndex()) {
                val receiver = when (member) {
                    open -> subject
                    reference -> "input"
                    else -> null
                }
                val input = listOfNotNull(receiver)
                println("case captured $i " + listOf(
                    inspect(member),
                    safe { member.contextParameters.map { p -> p.name } },
                    safe { member.parameters.map { p -> listOf(p.kind, p.index, p.name, p.isOptional) } },
                    safe { member.call(*(input + "ok").toTypedArray()) },
                    safe { member.callBy(member.parameters.zip(input).toMap()) },
                    safe { member.callBy(mapOf(member.valueParameters.single() to "named")) },
                    safe { member.call() },
                ))
            }
        }
    }
}
