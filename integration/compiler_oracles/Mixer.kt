package boundary

import kotlin.reflect.KFunction
import kotlin.reflect.KMutableProperty
import kotlin.reflect.KMutableProperty0
import kotlin.reflect.KMutableProperty1
import kotlin.reflect.KProperty

const val LIMIT = 9
class Mixer {
    lateinit var title: String
    var level = 1
    operator fun plus(delta: Int) = level + delta
}

private fun flags(property: KProperty<*>) = "${property.isConst}:${property.isLateinit}"

private fun adjust(value: KMutableProperty<Int>, mixer: Mixer): Any? {
    value.setter.call(mixer, 3)
    return value.getter.call(mixer)
}

private fun change(value: KMutableProperty1<Mixer, Int>, mixer: Mixer): Any? {
    value.setter.call(mixer, 5)
    return value.getter.call(mixer)
}

private fun finish(value: KMutableProperty0<Int>): Any? {
    value.setter.call(7)
    return value.getter.call()
}

private fun operator(method: KFunction<*>, mixer: Mixer) =
    "${method.isOperator}:${method.isInfix}:${method.call(mixer, 2)}"

fun main() {
    val mixer = Mixer()
    val max = flags(::LIMIT)
    val title = flags(Mixer::title)
    val stored = flags(Mixer::level)
    val first = adjust(Mixer::level, mixer)
    val second = change(Mixer::level, mixer)
    val last = finish(mixer::level)
    val combined = operator(Mixer::plus, mixer)
    println("mixer|$max|$title|$stored|$first:$second:$last|${mixer.level}|$combined")
}
