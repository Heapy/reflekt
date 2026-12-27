@file:OptIn(ExperimentalContextParameters::class)

package cases

import kotlin.reflect.*
import kotlin.reflect.full.*

@Target(AnnotationTarget.VALUE_PARAMETER)
annotation class ContextTag(val text: String)

class ContextOwner {
    var entries = 0

    context(@ContextTag("first") who: String, n: Int)
    fun greet(left: String = who): String {
        entries++
        return left + n
    }

    context(who: String, n: Int)
    fun Double.greetExt(left: String = who) = toString() + left + n

    context(n: Int)
    val description get() = "value=" + n

    context(_: CharSequence)
    fun anonymous() = 0

    context(who: String)
    suspend fun delayed(n: Int = 1) = who + n

    context(value: T)
    fun <T> convert(): T = value

    context(`$context-message`: String)
    fun quoted() = `$context-message`

    context(_: CharSequence, _: Number)
    fun multiple() = 2

    fun plain() = 1
}

suspend fun compareContexts(type: KClass<ContextOwner>) {
    compareContextProperties(PropertyContexts::class)
    val subject = ContextOwner()
    val members = type.members.associateBy { it.name }
    for (name in listOf("greet", "greetExt", "anonymous", "description", "delayed", "convert", "quoted", "multiple", "plain")) {
        val member = members.getValue(name)
        val inputs = member.parameters
        val context = member.contextParameters
        val required = inputs.filterNot { it.isOptional }.associateWith {
            when {
                it.kind == KParameter.Kind.INSTANCE -> subject
                it.kind == KParameter.Kind.EXTENSION_RECEIVER -> 3.2
                it.name == "n" || it.type.classifier == Number::class -> 42
                else -> "name"
            }
        }
        check(context == inputs.filter { it.kind == KParameter.Kind.CONTEXT })
        val result = member.callSuspendBy(required)
        println("case context $name " + listOf(
            inputs.map { it.kind }, listOf(member is KProperty1<*, *>, member is KProperty2<*, *, *>),
            context.map { listOf(it.index, it.name, it.isOptional, it.isVararg) },
            context.map { it.findAnnotation<ContextTag>()?.text }, member.valueParameters.map { it.name },
            member.instanceParameter?.index, member.extensionReceiverParameter?.index,
            member.findParameterByName("who")?.index, result,
        ))
    }
    val member = members.getValue("greet")
    fun failure(action: () -> Any?) = runCatching(action).exceptionOrNull()?.javaClass?.simpleName
    val original = member.contextParameters
    var evaluations = 0
    fun evaluated(): KCallable<*> = member.also { evaluations++ }
    val keys = evaluated().contextParameters
    println("case context calls " + listOf(
        evaluations, original == keys, member.call(subject, "a", 9, "b"),
        member.callBy(mapOf(keys[1] to 5, keys.first() to "c", member.instanceParameter!! to subject)),
        failure { member.callBy(mapOf(member.instanceParameter!! to subject)) },
        failure { member.call(subject, "a", "wrong", "b") },
        failure { member.call(subject, "a", 3) }, subject.entries,
    ))
}
