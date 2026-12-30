@file:OptIn(ExperimentalContextParameters::class)

package cases

import kotlin.jvm.internal.CallableReference
import kotlin.reflect.*
import kotlin.reflect.full.*

open class ContextBase<T> {
    val events = mutableListOf<String>()
    fun <V> remember(value: V): V = value.also { events += "default:$it" }

    context(@ContextTag("who") who: T, @ContextTag("count") count: Int)
    open fun render(first: T = remember(who), last: Int = remember(count + 1)): String =
        "base:$first:$last".also { events += "render" }

    context(@ContextTag("anonymous") _: CharSequence, @ContextTag("number") _: Number)
    fun unnamed(value: String = "value") = value

    context(@ContextTag("quoted") `$context-String`: String)
    fun quotedName() = `$context-String`

    context(@ContextTag("extension") who: T)
    open fun String.attach(prefix: String = "[$who]") = prefix + this

    context(@ContextTag("suspend") who: T)
    open suspend fun delayedContext(value: String = "[$who]") = "base:$value"

    context(@ContextTag("nested") items: List<T?>)
    fun nestedContext(value: T? = items.first()) = value

    context(@ContextTag("method") item: R)
    fun <R> methodContext(value: R = item) = value

    context(@ContextTag("wide") who: T)
    open fun wide(a: T = who, b: T = a, c: T = b, d: T = c) = listOf(a, b, c, d)
}

class InheritedContext : ContextBase<String>()
open class NestedContext<T> : ContextBase<List<T>>()
class ConcreteContext : NestedContext<Int>()

open class OverridingContext : ContextBase<String>() {
    context(@ContextTag("override") local: String, n: Int)
    override fun render(first: String, last: Int) = "override:$first:$last".also { events += "override" }

    context(local: String)
    override suspend fun delayedContext(value: String) = "override:$value"

    context(local: String)
    override fun wide(a: String, b: String, c: String, d: String) = listOf(d, c, b, a)
}

class InheritedOverride : OverridingContext()

private fun KType.caption(): String {
    val owner = when (val c = classifier) {
        is KClass<*> -> c.simpleName
        is KTypeParameter -> c.name
        else -> null
    }
    return "$owner" + arguments.map { it.type?.caption() } + if (isMarkedNullable) "?" else ""
}

// An unmodified caller resolves the reference through its JVM signature.
private fun KCallable<*>.checkContextReference() {
    if (this !is CallableReference) return
    val reflected: KCallable<*> = compute()
    if (reflected === this) return
    check(reflected.parameters.map { it.kind } == parameters.map { it.kind })
}

private suspend fun examineContexts(subject: ContextBase<*>, type: KClass<*>, seed: Any) {
    val members = type.members.associateBy { it.name }
    for ((name, args) in linkedMapOf(
        "render" to listOf(seed, 4),
        "unnamed" to listOf("label", 5),
        "quotedName" to listOf("q"),
        "attach" to listOf(seed, "!"),
        "delayedContext" to listOf(seed),
        "nestedContext" to listOf(listOf(seed, null)),
        "methodContext" to listOf(17),
        "wide" to listOf(seed),
    )) {
        val member = members.getValue(name)
        member.checkContextReference()
        val context = member.contextParameters
        val inputs = member.parameters
        check(context == inputs.filter { it.kind == KParameter.Kind.CONTEXT })
        val values = when (name) {
            "render" -> listOf(seed, 5)
            "unnamed" -> listOf("value")
            "quotedName" -> emptyList()
            "attach", "delayedContext" -> listOf("[$seed]")
            "nestedContext" -> listOf(seed)
            "methodContext" -> listOf(17)
            else -> List(4) { seed }
        }
        val slots = listOf(subject) + args
        val explicit = member.callSuspend(*(slots + values).toTypedArray())
        val key = "${type.simpleName}.$name"
        println("case inheritedContext $key " + listOf(
            inputs.map { listOf(it.kind, it.index, it.name, it.type.caption()) },
            member.valueParameters.map { it.isOptional },
            context.map { it.findAnnotation<ContextTag>()?.text },
            context.map { it.name?.let { label -> member.findParameterByName(label) }?.index },
            member.returnType.caption(), explicit,
        ))

        // Compare successful default dispatch with its positional equivalent and check evaluation order.
        subject.events.clear()
        val required = inputs.filter { it.kind != KParameter.Kind.VALUE }.zip(slots).toMap()
        val dispatch = runCatching { member.callSuspendBy(required) }.fold({ value ->
            check(value == explicit) { "$key returned $value, expected $explicit" }
            val action = if (subject is OverridingContext) "override" else "render"
            val expected = if (name == "render") listOf("default:$seed", "default:5", action) else emptyList()
            check(subject.events == expected) { "$key produced ${subject.events}" }
            "invoked"
        }, { failure ->
            check(subject.events.isEmpty())
            failure.javaClass.simpleName
        })
        println("context dispatch $key $dispatch")
        println("context flags $key " + context.map { parameter ->
            runCatching { parameter.isOptional }.getOrElse { it.javaClass.simpleName }
        })
    }
}

interface AbstractContexts<T> {
    context(@ContextTag("absent") _: T, @ContextTag("label") label: String)
    fun accept()
}

abstract class AbstractContextLeaf : AbstractContexts<String>

suspend fun compareContextInheritance() {
    examineContexts(ContextBase<String>(), ContextBase::class, "base")
    examineContexts(InheritedContext(), InheritedContext::class, "leaf")
    examineContexts(ConcreteContext(), ConcreteContext::class, listOf(1, 2))
    examineContexts(OverridingContext(), OverridingContext::class, "real")
    examineContexts(InheritedOverride(), InheritedOverride::class, "fake")
    val literal = InheritedContext::class.members.single { it.name == "unnamed" }
    println("case inheritedContext literal " + listOf(
        literal.contextParameters.map { it.name }, literal.contextParameters.map { it.findAnnotation<ContextTag>()?.text },
        literal.call(InheritedContext(), "input", 9, "explicit"),
    ))
    val abstract = AbstractContextLeaf::class.members.single { it.name == "accept" }
    abstract.checkContextReference()
    println("case inheritedContext abstract " + abstract.contextParameters.map {
        listOf(it.index, it.name, it.type.caption(), it.findAnnotation<ContextTag>()?.text)
    })
    val subject = InheritedContext()
    val render = InheritedContext::class.members.single { it.name == "render" }
    val missing = runCatching {
        render.callBy(mapOf(render.instanceParameter!! to subject, render.contextParameters[1] to 4))
    }.getOrElse { it.javaClass.simpleName }
    println("context missing " + listOf(missing, subject.events))
}
