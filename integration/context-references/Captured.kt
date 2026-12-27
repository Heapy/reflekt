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
    fun safe(f: () -> Any?) = runCatching { f().toString() }.getOrElse { it.javaClass.simpleName }
    with("bound") {
        with(7) {
            val top: KCallable<*> = ::fromContext
            val bound: KCallable<*> = subject::greet
            val open: KCallable<*> = ContextOwner::greet
            val another: KCallable<*> = subject::greet
            val different: KCallable<*> = with(8) { subject::greet }
            val delayed: KCallable<*> = subject::delayed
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
