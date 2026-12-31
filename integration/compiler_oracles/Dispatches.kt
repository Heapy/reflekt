package boundary

import kotlin.jvm.JvmDefaultWithoutCompatibility
import kotlin.reflect.KClass

private val events = StringBuilder()

interface Dispatch<T> {
    val code: String
    fun send(id: T, prefix: String? = code.also { events.append('p') },
             count: Int = (prefix?.length ?: 0).also { events.append('c') }): String {
        events.append('s')
        return "$prefix-$id-$count"
    }
}

open class Office : Dispatch<Int> { override val code = "office" }
class Annex : Office()
class Courier : Dispatch<Int> { override val code = "van" }

@JvmDefaultWithoutCompatibility
class Counter : Dispatch<Int> { override val code = "counter" }

private fun attempt(rejects: Boolean, call: () -> Any?) = try {
    call()
} catch (failure: IllegalArgumentException) {
    if (!rejects) throw failure
    "rejected"
}

private fun read(owner: KClass<*>, receiver: Any, rejects: Boolean = false): String {
    val send = owner.members.single { it.name == "send" }
    val (target, id, prefix, count) = send.parameters
    val args = mapOf(id to 2, target to receiver)
    events.clear()
    val direct = attempt(rejects) { send.call(receiver, 1, "box", 5) }
    val supplied = attempt(rejects) { send.callBy(args + (count to 7) + (prefix to null)) }
    val first = send.callBy(args + (count to 6))
    val last = send.callBy(args + (prefix to null))
    val both = send.callBy(args)
    return "$direct:$supplied:$first:$last:$both:$events"
}

fun main() {
    val other = Courier()
    val results = listOf(
        read(Office::class, other, rejects = true), read(Annex::class, other, rejects = true),
        read(Annex::class, Office()), read(Counter::class, other),
    )
    println("dispatch|$results")
}
