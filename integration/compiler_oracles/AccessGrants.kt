package boundary

import kotlin.reflect.KClass
import kotlin.reflect.KMutableProperty
import kotlin.reflect.full.declaredMemberProperties
import kotlin.reflect.jvm.isAccessible

class Settings {
    var stored = 1
    var limited = 2
        private set
    private var hidden = 3
    var computed: Int
        get() = stored
        set(value) { stored = value }
}

// Enabling an accessor can also grant access to a shared backing field.
// Observe the other handles after each grant and revocation without invoking them.
private fun transitions(property: KMutableProperty<*>): String {
    val handles = listOf(property, property.getter, property.setter)
    fun state() = handles.mapIndexed { i, handle -> if (handle.isAccessible) "PGS"[i] else '-' }
        .joinToString("")

    val states = mutableListOf(state())
    for (accessor in handles.drop(1)) {
        accessor.isAccessible = true
        states += state()
        property.isAccessible = true
        states += state()
        accessor.isAccessible = false
        states += state()
        property.isAccessible = false
        states += state()
    }
    val visibility = handles.map { it.visibility }
    return property.name + ":" + visibility + ":" + states.joinToString("/")
}

private fun inspect(type: KClass<*>) = type.declaredMemberProperties
    .filterIsInstance<KMutableProperty<*>>().map(::transitions).sorted()

fun main() {
    val constructors = listOf(AccessCard::class, Client::class).map { it.constructors.single() }
    val access = constructors.map { it.visibility }
    println("settings.access|${inspect(Settings::class)}|$access:${external.State.events}")
}

@Retention(AnnotationRetention.BINARY) annotation class Registered
class AccessCard @Registered constructor(key: external.Transport?)
class Client private constructor(keys: List<external.Channel>)
