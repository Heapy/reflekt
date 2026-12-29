package boundary

import kotlin.reflect.*

@Target(AnnotationTarget.VALUE_PARAMETER)
@Retention(AnnotationRetention.BINARY)
annotation class Serialized

@Target(AnnotationTarget.VALUE_PARAMETER)
@Retention(AnnotationRetention.SOURCE)
annotation class SourceOnly

class LocalSlots {
    var plain = 0
    @setparam:Serialized var binary = 0
    @setparam:SourceOnly var source = 0
    @setparam:Label("present") var runtime = 0
    var explicit = 0
        set(@Label("written") number) { field = number }
}

class InheritedSlots : Service(), Protocol

class OverriddenSlots : Service(), Protocol {
    @setparam:Label("local") override var topic = "test"
    override fun submit(@Label("request") text: String) = text
}

private fun readSlot(fn: KCallable<*>): String {
    val slot = fn.parameters.last()
    val labels = slot.annotations.filterIsInstance<Label>().map { it.value }
    return listOf(slot.name, slot.index, slot.kind, (slot.type.classifier as KClass<*>).simpleName, labels)
        .joinToString(":")
}

private fun signature(type: KClass<*>) = type.members.mapNotNull {
    when {
        it is KMutableProperty<*> -> it.name + "=" + setter(it.setter)
        it is KFunction<*> && it.name == "submit" -> it.name + "=" + readSlot(it)
        else -> null
    }
}.sorted()

fun main() {
    println("method.parameters|" + signature(LocalSlots::class) + "|" + signature(InheritedSlots::class) +
        "|" + signature(OverriddenSlots::class) + "|" + signature(SetterStorage::class))
}

private fun setter(fn: KCallable<*>): String {
    val labels = fn.annotations.filterIsInstance<Label>().map { it.value }
    return "${readSlot(fn)}:${fn.isOpen}:$labels"
}

class SetterStorage {
    @set:Label("unused") private var hidden = 0
    @JvmField @set:Label("unused") var field = 0
    @set:Label("visible") var restricted = 0
        protected set
    @setparam:Label("delegate") var delegated: Int by kotlin.properties.Delegates.notNull()
    @set:Label("real") private var custom = 0
        set(input) { field = input }
}
