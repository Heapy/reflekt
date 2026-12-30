package cases

import kotlin.reflect.*
import kotlin.reflect.full.*

open class KeyParent<T>(var stored: T) {
    fun update(value: T): T = value.also { stored = it }
}

class KeyOwner(val name: String, val size: Int = 3) : KeyParent<String?>(name) {
    fun text(value: String? = "default") = "$name:$value"
    fun text(value: Int) = "$name#$value"
    suspend fun later(value: String? = "default") = text(value)
}

private fun exchange(label: String, local: KCallable<*>, foreign: KCallable<*>?, vararg values: Any?) {
    val external = foreign ?: forJava(local)
    val keys = NativeKeys.parameters(external)
    val inputs = local.parameters
    check(inputs == keys && keys == inputs && keys.hashCode() == inputs.hashCode()) { label }
    if (foreign is KProperty.Accessor<*>) check((local == foreign) == (foreign == local))
    fun result(value: Any?) = if (value is KeyOwner) value.name + value.size else value
    val incoming = result(local.callBy(keys.zip(values).toMap()))
    val outgoing = result(NativeKeys.invoke(external, inputs.zip(values).toMap()))
    println("case foreign-keys $label $incoming $outgoing")
}

suspend fun compareForeignKeys() {
    val owner = KeyOwner("one")
    val other = KeyOwner("two")
    val members = KeyOwner::class.members
    val literal: (KeyOwner, String?) -> String = KeyOwner::text
    val text = members.single { it.name == "text" && it.parameters.last().type.classifier == String::class }
    val raw = NativeKeys.mirror(literal as KCallable<*>)
    exchange("constructor", KeyOwner::class.constructors.single(), NativeKeys.mirror(::KeyOwner), "new")
    exchange("omitted", text, raw, owner)
    exchange("null", text, raw, owner, null)
    exchange("inherited", members.single { it.name == "update" }, NativeKeys.mirror(KeyOwner::update), owner, "set")
    exchange("bound", owner::update, NativeKeys.mirror(owner::update), "bound")

    val property = members.single { it.name == "stored" } as KMutableProperty<*>
    val native = NativeKeys.mirror(KeyOwner::stored) as KMutableProperty<*>?
    exchange("getter", property.getter, native?.getter, owner)
    exchange("setter", property.setter, native?.setter, owner, "changed")
    exchange("property", property, native, owner)

    val delay = members.single { it.name == "later" }
    val external = NativeKeys.mirror(KeyOwner::later) ?: forJava(delay)
    val (receiver, value) = NativeKeys.parameters(external)
    val result = delay.callSuspendBy(mapOf(receiver to owner, value to "now"))
    println("case foreign-keys suspend $result " + delay.callSuspendBy(mapOf(receiver to owner)))

    val overload = members.single { it.name == "text" && it != text }
    val wrong = NativeKeys.parameters(raw ?: forJava(text))
    val bound = NativeKeys.parameters(NativeKeys.mirror(other::update) ?: forJava(other::update))
    check(runCatching { overload.callBy(mapOf(wrong[0] to owner, wrong[1] to 4)) }.exceptionOrNull() is IllegalArgumentException)
    check(runCatching { owner::update.callBy(mapOf(bound.single() to "bad")) }.exceptionOrNull() is IllegalArgumentException)
    check(property.getter.parameters.first() != property.setter.parameters.first())
    println("case foreign-keys rejected ${owner.stored} ${other.stored}")
}
