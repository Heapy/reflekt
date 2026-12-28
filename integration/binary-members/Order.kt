package frozen

import kotlin.reflect.*
import raw.OrderBase
import raw.OrderContract
import raw.OrderMark
import raw.SplitBase
import raw.SplitContract

class SplitInterface : SplitContract, OrderBase()
abstract class SplitParent : OrderContract, SplitBase()
class ContractFirst : OrderContract, OrderBase()
class ParentFirst : OrderBase(), OrderContract
abstract class AbstractContract : OrderContract
class Declared : OrderContract, OrderBase() {
    override var @receiver:OrderMark("local") String.caption: String
        get() = this
        set(@OrderMark("local-value") value) { require(value.isNotEmpty()) }

    @OrderMark("local")
    @get:OrderMark("local-read")
    @set:OrderMark("local-write")
    @setparam:OrderMark("local-value")
    override var label = "declared"

    @OrderMark("local")
    override fun submit(@OrderMark("local-value") text: String) = "local:$text"
}

private fun List<Annotation>.origin() = filterIsInstance<OrderMark>().map { it.owner }

private fun describe(item: KCallable<*>) =
    listOf(item.isAbstract, item.isOpen, item.isFinal, item.annotations.origin())

private fun receiverSlots(members: Collection<KCallable<*>>) = listOf("code", "caption", "contextual", "unmarked", "measure").map { name ->
    val callable = members.single { it.name == name }
    listOfNotNull(callable, (callable as? KProperty<*>)?.getter, (callable as? KMutableProperty<*>)?.setter).map { member ->
        member.parameters.map { listOf(it.kind, it.name, it.annotations.origin()) }
    }
}

internal fun inspectPropertyOrder() {
    for (type in listOf(SplitInterface::class, SplitParent::class)) {
        val members = type.members
        val fixed = members.single { it.name == "fixed" }
        val submit = members.single { it.name == "submit" }
        println("partial-order " + type.simpleName + " " + listOf(fixed, submit).map(::describe))
    }
    val samples = listOf(ContractFirst(), ParentFirst(), Declared())
    for (type in samples.map { it::class } + AbstractContract::class) {
        val members = type.members
        val fixed = members.single { it.name == "fixed" } as KProperty<*>
        val label = members.single { it.name == "label" } as KMutableProperty<*>
        val submit = members.single { it.name == "submit" }
        val slots = listOf(fixed, fixed.getter, label, label.getter, label.setter, submit)
        val parameterOrigins = listOf(label.setter, submit).map { it.parameters.last().annotations.origin() }
        val edges = listOf("plain", "binary").map { name ->
            val field = members.single { it.name == name && it is KProperty<*> } as KMutableProperty<*>
            val method = members.single { it.name == name && it is KFunction<*> }
            listOf(field.getter.annotations, field.setter.annotations, field.setter.parameters.last().annotations,
                method.annotations, method.parameters.last().annotations).map { it.origin() }
        }
        println("receiver-order " + type.simpleName + " " + receiverSlots(members))
        val sample = samples.singleOrNull { it::class == type }
        val result = sample?.let {
            check(fixed.call(it) == 7)
            label.setter.call(it, "write")
            check(label.getter.call(it) == "write")
            submit.call(it, "ok")
        }
        println("property-order " + type.simpleName + " " + slots.map(::describe) + " " + parameterOrigins + " " + result + " " + edges)
    }
}

class WriterFirst : shared.IntersectionBase(), shared.IntersectionContract<String>
class ReaderFirst : shared.IntersectionContract<String>, shared.IntersectionBase()

interface LocalRead {
    val label: String
    val projected: CharSequence
    infix operator fun plus(arg: Int): Int
}

open class LocalWrite {
    var label = "local"
    var projected = "narrow"
    fun plus(arg: Int) = arg
}

open class LocalReader : LocalRead, LocalWrite()
class LocalWriter : LocalWrite(), LocalRead
class IntersectionLeaf : LocalReader()

private fun propertyView(sample: Any, property: KProperty<*>, full: Boolean, modern: Boolean): List<Any?> {
    val mutable = property is KMutableProperty<*>
    val initial = property.getter.call(sample)
    if (property is KMutableProperty<*>) {
        val result = runCatching { property.setter.call(sample, "changed") }
        // F20. Full 2.4 reports a var but cannot call its setter when the first parent declares a val.
        if (full && !modern && (sample is ReaderFirst || sample is LocalReader)) {
            check(result.exceptionOrNull()?.javaClass?.name == "kotlin.reflect.jvm.internal.KotlinReflectionInternalError") { result }
            check(property.getter.call(sample) == initial)
        } else {
            check(result.getOrThrow() == Unit && property.getter.call(sample) == "changed")
        }
    }
    return listOf(property.name, mutable, property.isAbstract, property.isFinal, initial)
}

internal fun inspectIntersections(full: Boolean, modern: Boolean) {
    for (sample in listOf(WriterFirst(), ReaderFirst(), LocalWriter(), LocalReader(), IntersectionLeaf())) {
        val members = sample::class.members
        val local = sample is LocalWrite
        val views = listOf("label", "projected").map { name ->
            propertyView(sample, members.single { it.name == name } as KProperty<*>, full, modern)
        }
        val methods = (if (local) listOf("plus") else listOf("plus", "minus", "applyAll", "nativeCall")).map { name ->
            val fn = members.single { it.name == name } as KFunction<*>
            if (name == "plus" || name == "minus") check(fn.call(sample, 41) == 41)
            listOf(fn.name, fn.isOperator, fn.isInfix, fn.isInline, fn.isExternal, fn.isFinal)
        }
        println("intersection-order " + sample::class.simpleName + " " + views + " " + methods)
    }
}
