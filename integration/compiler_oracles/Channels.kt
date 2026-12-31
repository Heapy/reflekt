@file:Suppress("REDUNDANT_PROJECTION")
package boundary

import kotlin.reflect.KClass
import kotlin.reflect.KType
import kotlin.reflect.full.allSuperclasses
import kotlin.reflect.full.allSupertypes
import kotlin.reflect.full.hasAnnotation

class Sentinel
typealias Render = String.(Int) -> String
interface Slot<T>
open class Group<T> : Slot<List<T>>
class Picture : Group<Render>()
class Text : Group<(String, Int) -> String>()
class Batch : Slot<List<out Render?>>
class Stream<T> : Group<T>()

private fun KType.mark() = when {
    this.hasAnnotation<ExtensionFunctionType>() -> "receiver"
    else -> "plain"
}

private fun Collection<KType>.slot(): String {
    val list = single { it.classifier == Slot::class }.arguments.single().type!!
    val arg = list.arguments.single()
    val type = arg.type!!
    return "${arg.variance}:${type.isMarkedNullable}:${type.mark()}"
}

fun main() {
    val generic = Stream::class.allSuperclasses.map { it.simpleName }.sortedBy { it }
    val pictures = Picture::class.allSupertypes.slot()
    val ordinary = Text::class.allSupertypes.slot()
    val direct = Batch::class.supertypes.slot()
    val repeated = Batch::class.allSupertypes.slot()
    println("channels|$generic|$pictures|$ordinary|$direct|$repeated")
}
