package cases

import kotlin.reflect.KFunction

class BoundTarget(val id: String) {
    var hashes = 0
    var calls = 0
    override fun equals(other: Any?) = other is BoundTarget && id == other.id
    override fun hashCode() = id.hashCode().also { hashes++ }

    fun render(value: String, suffix: String = "!"): String {
        calls++
        return id + value + suffix
    }
}

fun BoundTarget?.nullableRender(value: String) = (this?.id ?: "null") + value

private fun crossCall(target: KFunction<String>, keys: KFunction<String>) = runCatching {
    target.callBy(mapOf(keys.parameters.first() to "x"))
}.fold({ it }, { it.javaClass.name })

fun compareBoundParameters() {
    val first = BoundTarget("a")
    val equal = BoundTarget("a")
    val other = BoundTarget("b")
    val fn = first::render
    val repeated = first::render
    val peer = equal::render
    val foreign = other::render
    val (value, suffix) = fn.parameters
    println("case boundKeys " + listOf(
        value == repeated.parameters[0], value == peer.parameters[0], value == foreign.parameters[0],
        value == BoundTarget::render.parameters[1], value == suffix,
        value.hashCode() == peer.parameters[0].hashCode(), first.hashes, equal.hashes,
    ))
    println("case boundCalls " + listOf(
        crossCall(fn, repeated), crossCall(peer, fn), crossCall(foreign, fn),
        foreign.callBy(mapOf(foreign.parameters[0] to "y", suffix to "?")),
        peer.callBy(mapOf(value to "y", suffix to "?")),
        runCatching { fn.callBy(emptyMap()) }.exceptionOrNull()?.javaClass?.name,
        first.calls, equal.calls, other.calls,
    ))
    val none: BoundTarget? = null
    val bound = none::nullableRender
    val again = none::nullableRender
    println("case boundNull " + listOf(
        bound.parameters == again.parameters, bound.parameters == first::nullableRender.parameters,
        crossCall(again, bound), crossCall(first::nullableRender, bound),
    ))
}
