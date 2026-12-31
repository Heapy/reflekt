package boundary

import external.Formats
import external.Transfers

abstract class Queue : Transfers

private fun List<Annotation>.format() =
    filterIsInstance<Formats>().single().kind.java.typeName.removePrefix("java.lang.")

fun main() {
    val methods = Queue::class.members.filter { it.name == "send" }
    val tags = methods.map {
        val parameter = it.parameters.last()
        val key = parameter.type.arguments.single().type?.classifier
        val kind = when (key) {
            Int::class -> "number"
            Long::class -> "large"
            else -> "other"
        }
        "$kind:${it.annotations.format()}:${parameter.annotations.format()}:${it.isAbstract}"
    }.sorted()
    println("transfers|$tags")
}
