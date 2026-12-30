package frozen

import kotlin.reflect.*
import shared.*

class Mapped : Mapper<String>, ConcreteMapper()
class ReverseMapped : ConcreteMapper(), Mapper<String>

open class HiddenFirst : HiddenPort<String>, HiddenService()
class HiddenRelay : HiddenFirst()
class HiddenReverse : HiddenService(), HiddenPort<String>
open class HiddenJoined : HiddenPort<String>, HiddenAlias, HiddenService()
class HiddenJoinedRelay : HiddenJoined()
class DelayedChild : DelayedPort<String>, LabelService()

interface AbstractMapper : Mapper<String>
interface DefaultMapper : Mapper<String> {
    override fun map(value: String) = value
}
abstract class ThroughDefault : AbstractMapper, DefaultMapper
abstract class WithUnindexedParent : excluded.OutsideMapper, DefaultMapper

// Both parent methods can appear in the same replacement JAR. A new merged row must
// never eliminate itself when the second parent originally supplied the visible method.
abstract class EvolvingChild : EvolvingBase(), EvolvingPort
abstract class ReverseChild : EvolvingPort, EvolvingBase()
abstract class EvolvingLeaf : EvolvingChild()

private fun checkDelayedBridge() {
    val owner = DelayedChild()
    val members = DelayedChild::class.members
    val method = members.single { it.name == "echo" }
    val property = members.single { it.name == "text" } as KMutableProperty<*>
    check(method.call(owner, "ok") == "ok" && annotationLoads.isEmpty())
    check(method.annotations.size == 1)
    if (annotationLoads.size > 1) {
        val order = DelayedPort::class.java.declaredMethods.flatMap {
            when (it.name) {
                "echo" -> listOf("method", "input")
                "getText" -> listOf("getter")
                "setText" -> listOf("setter", "value")
                else -> emptyList()
            }
        }
        check(annotationLoads == order) { "$annotationLoads != $order" }
    } else check(annotationLoads == listOf("method"))
    fun observe(annotations: List<Annotation>): Int {
        check(annotations.size == 1)
        return annotationLoads.size
    }
    val counts = listOf(annotationLoads.size, observe(method.parameters.last().annotations),
        observe(property.getter.annotations), observe(property.setter.parameters.last().annotations),
        observe(property.setter.annotations), observe(property.annotations))
    check(annotationLoads.sorted() == listOf("getter", "input", "method", "property", "setter", "value"))
    println("delayed-bridge $counts")
}

fun main() {
    checkDelayedBridge()
    println("array.views|" + arrayViews())
    for (instance in listOf(HiddenFirst(), HiddenRelay(), HiddenReverse(), HiddenJoined(), HiddenJoinedRelay())) {
        val members = instance::class.members
        val method = members.single { it.name == "exchange" }
        val title = members.single { it.name == "title" } as KProperty<*>
        val status = members.single { it.name == "status" } as KMutableProperty<*>
        check(method.call(instance, "input") == "input")
        status.setter.call(instance, "changed")
        check(status.getter.call(instance) == "changed")
        println("hidden-bridge " + instance::class.simpleName + " " + listOf(
            method.isOpen, method.isAbstract, method.annotations.slot(), method.parameters.last().annotations.slot(),
            title is KMutableProperty<*>, title.annotations.slot(), title.getter.annotations.read(),
            status.annotations.slot(), status.getter.annotations.slot(), status.setter.annotations.slot(),
            status.setter.parameters.last().annotations.slot(),
        ))
    }
    for (type in listOf(EvolvingChild::class, ReverseChild::class, EvolvingLeaf::class)) {
        // Full 2.5 enumerates equal Kotlin names in a JVM identity-dependent order.
        // Compare both physical signatures, retaining multiplicity and every observable flag.
        val members = type.members.filter { it.name == "read" }.sortedBy { it.visibility?.name }
        println("evolving " + type.simpleName + " " + members.map {
            listOf(it.visibility, it.isOpen, it.isAbstract, it.parameters[1].name, it.returnType.classifier == String::class)
        })
    }
    for (type in listOf(ThroughDefault::class, WithUnindexedParent::class)) {
        val method = type.members.single { it.name == "map" }
        println("default-method " + type.simpleName + " " + listOf(method.isOpen, method.isAbstract))
    }
    fun List<Annotation>.mark() = filterIsInstance<Mark>().single().value
    for (instance in listOf(Mapped(), ReverseMapped())) {
        val members = instance::class.members
        val method = members.single { it.name == "map" }
        val property = members.single { it.name == "item" } as KMutableProperty<*>
        val setter = property.setter
        check(method.call(instance, "input") == "input")
        check(property.call(instance) == "result")
        setter.call(instance, "changed")
        check(property.getter.call(instance) == "changed")
        println("bridge " + instance::class.simpleName + " " + listOf(
            method.annotations.mark(), method.parameters.last().annotations.mark(), method.isFinal,
            property.annotations.mark(), property.getter.annotations.mark(), property.isAbstract,
            setter.annotations.mark(), setter.parameters.last().annotations.mark(), setter.isAbstract,
        ))
    }
}
