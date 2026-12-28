package frozen

import kotlin.coroutines.*
import kotlin.reflect.*
import kotlin.reflect.full.*
import kotlin.reflect.jvm.isAccessible
import shared.*

class Child : Parent<String>() {
    val mine = 13
    override fun own() = "own"
}

class ContextChild : ContextParent()
class ContextOverride : ContextParent() {
    context(n: Int)
    override val code: Int get() = n + 2
}

private fun inspectContext(type: KClass<*>, sample: ContextParent, full: Boolean) {
    val code = type.members.single { it.name == "code" } as KProperty<*>
    val entry = type.members.single { it.name == "entry" } as KMutableProperty<*>
    fun invoke(callable: KCallable<*>, vararg values: Any) =
        callable.callBy(callable.parameters.zip(values.asList()).toMap())
    for (fn in listOf(code, entry, code.getter, entry.getter, entry.setter)) {
        check(fn.parameters.first().type.classifier == type) { fn.parameters }
    }
    entry.setter.call(sample, 2, 8)
    check(sample.saved == 6)
    invoke(entry.setter, sample, 9, 21)
    check(sample.saved == 12)
    val positional = listOf(code, code.getter, entry, entry.getter).map { fn ->
        val value = fn.call(sample, 5)
        val named = runCatching { invoke(fn, sample, 5) }
        val optional = runCatching { fn.parameters.map { it.isOptional } }
        if (full && KotlinVersion.CURRENT == KotlinVersion(2, 4, 21)) {
            // F2. Only inherited context reads fail in the old descriptor implementation.
            for (result in listOf(named, optional)) {
                check(result.exceptionOrNull()?.javaClass == IndexOutOfBoundsException::class.java) { result }
            }
        } else {
            check(named.getOrThrow() == value)
            check(optional.getOrThrow() == listOf(false, false))
        }
        value
    }
    println("context-owner=$positional")
}

class Outer {
    inner class Leaf : Parent<String>()
}

private fun inspectInner() {
    val type = Outer.Leaf::class
    val owner = Outer().Leaf()
    val members = type.members
    println("inner-members=" + members.map { it.name }.sorted())
    println("inner-dispatch=" + listOf(
        members.single { it.name == "mode" }.call(owner),
        members.singleOrNull { it.name == "late" }?.call(owner),
        members.singleOrNull { it.name == "added" }?.let { it.callBy(mapOf(it.parameters.first() to owner)) },
    ))
}

class GrandChild : Parent2(), java.io.Serializable

open class Local : Parent<String>()
class LocalLeaf : Local()

class CovChild : Parent<String>() {
    @Mark("child") override fun convert(value: String): String = "child:$value"
}

private fun invokeSuspend(action: suspend () -> Any?): Any? {
    var outcome: Result<Any?>? = null
    action.startCoroutine(object : Continuation<Any?> {
        override val context = EmptyCoroutineContext
        override fun resumeWith(result: Result<Any?>) { outcome = result }
    })
    return checkNotNull(outcome).getOrThrow()
}

private fun assertDenied(callable: KCallable<*>, sample: Any, full: Boolean) {
    val failure = runCatching { callable.call(sample) }.exceptionOrNull()
    if (full) {
        check(failure?.javaClass?.name == "kotlin.reflect.full.IllegalCallableAccessException")
        check(failure.cause is IllegalAccessException)
    } else check(failure is IllegalAccessException)
    check(!callable.isAccessible)
}

private fun <T : Any> properties(type: KClass<T>, sample: T) {
    val mode = type.memberProperties.single { it.name == "mode" }
    println("mode=" + listOf(mode is KMutableProperty<*>, mode.get(sample)))
    type.memberProperties.singleOrNull { it.name == "delegated" }?.let {
        it.isAccessible = true
        val delegate = it.getDelegate(sample) as Lazy<*>
        println("delegate=" + listOf(delegate.isInitialized(), it.get(sample), delegate.isInitialized()))
        it.isAccessible = false
    }
    type.memberProperties.singleOrNull { it.name == "store" }?.let {
        val prop = it as KMutableProperty1<T, Int>
        val before = prop.get(sample)
        prop.set(sample, before + 1)
        val middle = prop.getter.call(sample)
        prop.setter.call(sample, middle + 1)
        println("mutated=" + listOf(before, middle, prop.call(sample),
            prop.getter.annotations.filterIsInstance<Mark>().map { it.value },
            prop.setter.annotations.filterIsInstance<Mark>().map { it.value },
            prop.setter.parameters.last().annotations.filterIsInstance<Mark>().map { it.value }))
    }
    type.memberExtensionProperties.singleOrNull { it.name == "decorate" }?.let {
        val prop = it as KProperty2<T, String, String>
        println("decorated=" + listOf(prop.get(sample, "yes"), prop.call(sample, "done")))
    }
    type.memberExtensionProperties.singleOrNull { it.name == "extensionVar" }?.let {
        val prop = it as KMutableProperty2<T, String, Int>
        val initial = prop.get(sample, "abc")
        prop.set(sample, "abc", 9)
        println("extensionVar=" + listOf(initial, prop.get(sample, "de")))
    }
}

private fun invoke(fn: KCallable<*>, sample: Any): Any? {
    val args = mapOf(fn.parameters.first() to sample)
    return when (fn.name) {
        "generic", "announce", "convert", "bounded" -> fn.call(sample, "accepted")
        "fail" -> {
            val error = runCatching { fn.callBy(args) }.exceptionOrNull()
            check(error is java.lang.reflect.InvocationTargetException && error.cause is IllegalStateException)
            error.cause!!.message
        }
        "delayed" -> invokeSuspend { fn.callSuspendBy(args) }
        "nested" -> fn.call(sample, listOf("accepted", null))
        "wide" -> fn.call(sample, "a", "b", "c")
        "foo" -> if (fn.parameters.size > 1) fn.call(sample, 9) else fn.call(sample)
        "optional" -> if (fn.parameters.last().isOptional) fn.callBy(args) else {
            check(runCatching { fn.callBy(args) }.exceptionOrNull() is IllegalArgumentException)
            fn.call(sample, 3)
        }
        else -> fn.callBy(args)
    }
}

private fun <T : Any> inspect(type: KClass<T>, sample: T, full: Boolean) {
    val members = type.members
    println("dynamic=" + members.map { it.name }.sorted())
    println("declared=" + type.declaredMembers.map { it.name }.sorted())
    println("fields=" + type.memberProperties.map { it.name }.sorted())
    println("functions=" + type.memberFunctions.map { it.name }.sorted())
    println("declared fields=" + type.declaredMemberProperties.map { it.name }.sorted())
    println("declared functions=" + type.declaredMemberFunctions.map { it.name }.sorted())
    println("extensions=" + type.memberExtensionFunctions.map { it.name }.sorted())
    println("extension fields=" + type.memberExtensionProperties.map { it.name }.sorted())
    properties(type, sample)
    val observed = setOf("label", "late", "store", "foo", "own", "added", "generic", "marker", "convert", "nested",
        "announce", "hidden", "extra", "wide", "optional", "bounded", "delayed", "many", "fail")
    for (fn in members.filter { it.name in observed }.sortedBy { it.name + it.parameters.size }) {
        if (fn.name == "hidden") {
            assertDenied(fn, sample, full)
            fn.isAccessible = true
            if (!full) check(!type.members.single { it.name == "hidden" }.isAccessible)
        }
        val result = invoke(fn, sample)
        if (fn.name == "hidden") {
            fn.isAccessible = false
            assertDenied(fn, sample, full)
        }
        // CHECK_CONTAINER
        val descriptor = listOf(
            fn.parameters.map { (it.type.classifier as? KClass<*>)?.simpleName },
            fn.parameters.map { it.isOptional }, fn.parameters.map { it.isVararg },
            (fn.returnType.classifier as? KClass<*>)?.simpleName,
            fn.returnType.arguments.map { listOf((it.type?.classifier as? KClass<*>)?.simpleName, it.type?.isMarkedNullable) },
            fn.typeParameters.flatMap { it.upperBounds }.map { (it.classifier as? KClass<*>)?.simpleName },
            fn.parameters.map { it.name }, fn.parameters.map { it.annotations.filterIsInstance<Mark>().map { it.value } },
            fn.isFinal, fn.isOpen, fn.isSuspend, fn.annotations.filterIsInstance<Mark>().map { it.value }, fn.visibility,
        )
        val again = type.members.single { it.name == fn.name && it.parameters.size == fn.parameters.size }
        check(fn == again && fn.hashCode() == again.hashCode())
        println(fn.name + "=" + result + " " + descriptor)
    }
}

fun main(args: Array<String>) {
    if (args.singleOrNull() == "callbacks") return inspectCallbacks()
    if (args.singleOrNull() == "raw") return inspectRaw()
    val full = args[0] == "oracle"
    checkInternal(minimal = !full, indexed = args[1] == "v2")
    inspectContext(ContextChild::class, ContextChild(), full)
    inspectContext(ContextOverride::class, ContextOverride(), full)
    inspectInner()
    inspectCallbacks()
    covariant()
    checkEdges()
    inspectPropertyOrder()
    inspectIntersections(full, KotlinVersion.CURRENT.isAtLeast(2, 5))
    println("literal=" + Child::class.members.map { it.name }.sorted())
    println("literal fields=" + Child::class.memberProperties.map { it.name }.sorted())
    println("literal functions=" + Child::class.memberFunctions.map { it.name }.sorted())
    val added = runCatching {
        Child::class.members.single { it.name == "added" }.callBy(
            mapOf(Child::class.members.single { it.name == "added" }.parameters.first() to Child()))
    }.getOrElse {
        if (it !is NoSuchElementException) throw it
        "absent"
    }
    println("fused=$added")
    val foo = runCatching { Child::class.members.single { it.name == "foo" }.name }
        .getOrElse {
            if (it !is IllegalArgumentException) throw it
            "overloaded"
        }
    println("foo=$foo")
    inspect(Child::class, Child(), full)
    inspect(GrandChild::class, GrandChild(), full)
    inspect(LocalLeaf::class, LocalLeaf(), full)
    inspect(CovChild::class, CovChild(), full)
    val label = Child::class.members.single { it.name == "label" }
    check(label == Child::label && label.parameters == Child::label.parameters)
    check(label != Parent<String>::label)
    println("trace=" + Trace.events)
}

class LeftFirst : DiamondLeft, DiamondRight
class RightFirst : DiamondRight, DiamondLeft
class AbstractFirst : AbstractLeft, Implemented
class ClassWins : Protocol, Solid()
class ClassFirst : Solid(), Protocol
class Tagged : Solid(), Evolving
class PublicShadow : Solid() {
    fun secret() = "child"
}

private fun <T : Any> inspectEdges(type: KClass<T>, sample: T) {
    val rows = type.members.filter { it.name !in setOf("equals", "hashCode", "toString") }
    val observed = rows.map { fn ->
        // CHECK_CONTAINER
        val args = when (fn.name) {
            "text", "diamond", "opened" -> arrayOf<Any?>(sample, "abc")
            "number" -> arrayOf<Any?>(sample, 5)
            "items" -> when (fn.parameters.last().type.arguments.single().type?.classifier) {
                String::class -> arrayOf<Any?>(sample, listOf("two"))
                Int::class -> arrayOf<Any?>(sample, listOf(2))
                else -> error("unrecognized generic overload")
            }
            else -> arrayOf<Any?>(sample)
        }
        val value = fn.call(*args)
        check(value == fn.callBy(fn.parameters.zip(args).toMap()))
        val marked = fn.annotations.filterIsInstance<Mark>().map { it.value }
        val parameter = fn.parameters.last().annotations.filterIsInstance<Mark>().map { it.value }
        listOf(fn.name, fn.isFinal, fn.isOpen, fn.isAbstract, fn.visibility, marked, parameter, value).toString()
    }
    check(rows.distinct().size == rows.size)
    println(type.simpleName + " edges=" + observed.sorted())
}

private fun checkEdges() {
    inspectEdges(LeftFirst::class, LeftFirst())
    inspectEdges(RightFirst::class, RightFirst())
    inspectEdges(AbstractFirst::class, AbstractFirst())
    inspectEdges(ClassFirst::class, ClassFirst())
    inspectEdges(ClassWins::class, ClassWins())
    inspectEdges(Tagged::class, Tagged())
    inspectEdges(PublicShadow::class, PublicShadow())
}

open class RawChild : Solid(), raw.Facet {
    fun local() = 3
}
class RawLeaf : RawChild()

private fun inspectRaw() {
    for (type in listOf(RawChild::class, RawLeaf::class)) {
        println("raw members=" + type.members.map { it.name }.sorted())
        println("raw functions=" + type.memberFunctions.map { it.name }.sorted())
        println("raw properties=" + type.memberProperties.map { it.name }.sorted())
        println("raw declarations=" + type.declaredMembers.map { it.name }.sorted())
    }
    println("raw literal=" + RawChild::class.members.map { it.name }.sorted())
    val fixed = runCatching { RawChild::class.members.single { it.name == "fixed" }.call(RawChild()) }
        .getOrElse {
            if (it !is IllegalArgumentException) throw it
            "overloaded"
        }
    println("raw fused=$fixed")
}
