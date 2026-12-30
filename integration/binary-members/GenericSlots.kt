package frozen

import kotlin.reflect.*
import shared.*

class ThroughInterface : TextAccess, ActionStore<String>("seed")
class BatchJoin : BatchView, BatchWriter<String>()
class ThroughClass : TextBase() {
    override var value = "seed"
    override fun swap(element: String) = value.also { value = element }
}

// Exercise the compiler and the cross-module linker with the same abstract JVM slot.
abstract class SourceStore<T> : ActionSlot<T> {
    abstract override var value: T
    abstract override fun swap(element: T): T
}
abstract class SourceJoin : TextAccess, SourceStore<String>()
abstract class BinaryJoin : TextAccess, AbstractStore<String>()
class SourceItem : SourceJoin() {
    override var value = "seed"
    override fun swap(element: String) = value.also { value = element }
}
class BinaryItem : BinaryJoin() {
    override var value = "seed"
    override fun swap(element: String) = value.also { value = element }
}

class SlotContractFirst : SlotContract, SlotStore<ContractText>("seed")
class SlotStorageFirst : SlotStore<ContractText>("seed"), SlotContract
class InterfaceOnly : SlotContract {
    override var entry: ContractText = "seed"
}

private inline fun observe(label: String, run: () -> Any?) {
    val result = try {
        run()
    } catch (failure: Throwable) {
        generateSequence(failure) { it.cause }.joinToString(" -> ") { it.javaClass.name }
    }
    println("$label $result")
}

private fun KType.className() = (classifier as KClass<*>).simpleName

interface MarkedChild : MarkedSlot
abstract class SlotBase : MarkedSlot
abstract class SlotLeaf : SlotBase()
abstract class SlotFirst : MarkedSlot, SlotLabel()
abstract class LabelFirst : SlotLabel(), MarkedSlot
abstract class DeclaredSlot : MarkedSlot {
    @SlotMark abstract override fun equals(@SlotMark other: Any?): Boolean
}

private fun inheritedObjectMethods() {
    val owners = listOf(MarkedSlot::class, MarkedChild::class, SlotBase::class, SlotLeaf::class,
        DeclaredSlot::class, SlotFirst::class, LabelFirst::class)
    for (owner in owners) {
        for (fn in owner.members.sortedBy { it.name }) {
            val method = fn.annotations.count { it is SlotMark }
            val values = fn.parameters.sumOf { parameter -> parameter.annotations.count { it is SlotMark } }
            observe("${owner.simpleName}.${fn.name} ${fn.isAbstract} ${fn.isOpen} $method/$values") {
                if (fn.parameters.size == 2) fn.call(1, 1) else fn.call(1)
            }
        }
    }
}

interface LocalRoute<T> {
    fun route(item: T, zone: String = "local") = "$zone-$item".also { require(item != 4) }
}

class LocalDepot : LocalRoute<Int>
open class BinaryDepot : SharedRoute<Int>
class DepotChild : BinaryDepot()
@kotlin.jvm.JvmDefaultWithoutCompatibility
class DirectDepot : SharedRoute<Int>

// The class forwarding method rejects other implementors. The interface default stub accepts them.
private fun forwardingDefaults() {
    val local = object : LocalRoute<Int> {}
    val shared = object : SharedRoute<Int> {}
    for ((owner, sibling) in listOf(
        LocalDepot::class to local, BinaryDepot::class to shared, DepotChild::class to shared,
    )) {
        val route = owner.members.single { it.name == "route" }
        val (receiver, item, zone) = route.parameters
        val args = mapOf(receiver to sibling, item to 2)
        check(runCatching { route.call(sibling, 1, "wrong") }.exceptionOrNull() is IllegalArgumentException)
        check(runCatching { route.callBy(args + (zone to "wrong")) }.exceptionOrNull() is IllegalArgumentException)
        val label = if (sibling === local) "local" else "shared"
        check(route.callBy(args) == "$label-2")
        val failure = runCatching { route.callBy(args + (item to 4)) }.exceptionOrNull()
        check(failure is java.lang.reflect.InvocationTargetException && failure.cause is IllegalArgumentException)
    }
    check(DepotChild::class.members.single { it.name == "route" }.call(BinaryDepot(), 3, "ok") == "ok-3")
    check(DirectDepot::class.members.single { it.name == "route" }.call(shared, 3, "ok") == "ok-3")
}

private fun wideDefaults() {
    val method = BatchJoin::class.members.single { it.name == "apply" }
    val keys = method.parameters
    for (receiver in listOf(BatchJoin(), BatchWriter<String>())) {
        val input = mapOf(keys.first() to receiver)
        check(method.callBy(input) == "null:1:2:3")
        val failure = runCatching { method.callBy(input + (keys[2] to -1)) }.exceptionOrNull()
        check(failure is java.lang.reflect.InvocationTargetException && failure.cause is IllegalArgumentException)
    }
}

private fun exercise(owner: KClass<*>, receiver: Any, oracle: Boolean) {
    println("owner ${owner.simpleName} receiver ${receiver::class.simpleName}")
    val method = owner.members.single { it.name == "swap" }
    val member = owner.members.single { it.name == "value" } as KMutableProperty<*>
    val keys = method.parameters
    val setter = member.setter
    val writerKeys = setter.parameters
    check(keys.last().type.className() == "String")
    check(writerKeys.last().type.className() == "String")
    check(keys.last().isOptional)
    if (owner == ThroughClass::class) {
        // F3. Full loses the erased default stub on a specialized override.
        val result = runCatching { method.callBy(mapOf(keys[0] to receiver)) }
        if (oracle) check(result.exceptionOrNull()?.javaClass?.name == "kotlin.reflect.jvm.internal.KotlinReflectionInternalError")
        else check(result.getOrThrow() == "seed")
    } else observe("default") { method.callBy(mapOf(keys[0] to receiver)) }
    for (item in listOf("ok", StringBuilder("wide"), null)) {
        observe("call") { method.call(receiver, item) }
        observe("named") { method.callBy(mapOf(keys[0] to receiver, keys[1] to item)) }
        observe("getter") { member.getter.call(receiver) }
        observe("set") { setter.call(receiver, item) }
        observe("setBy") { setter.callBy(mapOf(writerKeys[0] to receiver, writerKeys[1] to item)) }
        observe("result") { member.call(receiver) }
    }
}

private fun List<Annotation>.origins() = filterIsInstance<SlotOrigin>().map { it.source }

private fun inspect(receiver: Any) {
    val owner = receiver::class
    val property = owner.members.single { it.name == "entry" } as KMutableProperty<*>
    val writer = property.setter
    val value = writer.parameters.last()
    val result = property.returnType.className()
    check(result == property.getter.returnType.className() && result == value.type.className())
    println("${owner.simpleName} $result")
    println(listOf(property.annotations.origins(), property.getter.annotations.origins(),
        writer.annotations.origins(), value.annotations.origins()))
    check(property.call(receiver) == "seed")
    check(writer.call(receiver, "ok") == Unit)
    check(property.getter.call(receiver) == "ok")
    val wider = StringBuilder("wider")
    check(writer.call(receiver, wider) == Unit)
    check(property.getter.call(receiver) === wider)
    // Both child orders use the JVM method declared on SlotStore.
    val base = SlotStore("base")
    check(writer.call(base, wider) == Unit)
    check(property.getter.call(base) === wider)
    val other = InterfaceOnly()
    check(runCatching { writer.call(other, "changed") }.exceptionOrNull() is IllegalArgumentException)
    check(runCatching { property.getter.call(other) }.exceptionOrNull() is IllegalArgumentException)
    check(other.entry == "seed")
}

fun main(args: Array<String>) {
    val oracle = args.single() == "oracle"
    wideDefaults()
    forwardingDefaults()
    inheritedObjectMethods()
    for (owner in listOf(TextAccess::class, TextBase::class, ThroughInterface::class, ThroughClass::class)) {
        exercise(owner, ThroughInterface(), oracle)
        exercise(owner, ThroughClass(), oracle)
        exercise(owner, ActionStore("seed"), oracle)
    }
    for (owner in listOf(SourceJoin::class, BinaryJoin::class)) {
        exercise(owner, SourceItem(), oracle)
        exercise(owner, BinaryItem(), oracle)
        exercise(owner, ThroughInterface(), oracle)
    }
    inspect(SlotContractFirst())
    inspect(SlotStorageFirst())
}
