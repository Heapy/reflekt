package boundary

import demo.Envelope
import kotlin.reflect.full.instanceParameter
import kotlin.reflect.full.primaryConstructor

fun main() {
    val outer = Envelope("r")
    val reads = mutableListOf<Int>()
    val type = Envelope.Message::class
    val ctor = type.primaryConstructor!!
    val value = ctor.callBy(with(ctor.parameters) { mapOf(get(0) to outer, get(1) to "A", get(3) to "C") })
    check(with(value) { value.reservedOwner } === outer)
    reads += outer.reads
    val render = type.members.single { it.name == "render" }
    val result = render.callBy(with(render.parameters) { mapOf(get(0) to value, get(2) to "B", get(4) to "D") })
    reads += outer.reads
    val delayed = type.members.single { it.name == "delayed" }
    val body = delayed.callBy(mapOf(delayed.instanceParameter!! to value))
    reads += outer.reads
    println("outer.defaults|${value.enclosing === outer}|${value.b}|${value.d}|$result|$body|$reads")
}
