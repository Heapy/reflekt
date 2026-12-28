package writer

import kotlin.reflect.KMutableProperty

interface ReadOnly { val label: String }
open class Storage { var label = "start" }
class First : ReadOnly, Storage()
class Last : Storage(), ReadOnly

fun main() {
    for (sample in listOf(Last(), First())) {
        val label = sample::class.members.single { it.name == "label" }
        val update = if (label is KMutableProperty<*>) {
            runCatching { label.setter.call(sample, "next") }.exceptionOrNull()?.javaClass?.name ?: "ok"
        } else "val"
        println(listOf(sample::class.simpleName, update, sample.label))
    }
}
