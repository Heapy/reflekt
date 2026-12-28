package boundary

import kotlin.reflect.KClass
import kotlin.reflect.KType
import kotlin.reflect.KTypeParameter
import kotlin.reflect.full.allSuperclasses
import kotlin.reflect.full.allSupertypes
import kotlin.reflect.full.isSubtypeOf
import kotlin.reflect.full.superclasses
import kotlin.reflect.typeOf

interface Stream<out T>
interface Left<out T> : Stream<List<T?>>
interface Right<out T> : Stream<List<T?>>
open class Envelope<out T> : Left<T>, Right<T>
class Export : Envelope<Int>()

sealed interface Event {
    class Created : Event
    sealed class Closed : Event
    class Expired : Closed()
}

private fun render(type: KType): String {
    val label = when (val classifier = type.classifier) {
        is KClass<*> -> classifier.simpleName
        is KTypeParameter -> classifier.name
        else -> null
    }
    val arguments = if (type.arguments.isEmpty()) "" else
        type.arguments.joinToString(",", "<", ">") { it.type?.let(::render) ?: "*" }
    return "$label$arguments" + if (type.isMarkedNullable) "?" else ""
}

private fun names(types: Collection<KClass<*>>) = types.mapNotNull { it.simpleName }.sorted()

private fun inspect(type: KClass<*>) = type.allSupertypes.map(::render).sorted()

fun main() {
    val direct = Envelope::class.supertypes.map(::render).sorted()
    val generic = Export::class.allSupertypes.map(::render).sorted()
    val shared = inspect(Export::class)
    val parent = names(Export::class.superclasses)
    val raw = names(Export::class.allSuperclasses)
    val interfaces = names(Left::class.superclasses)
    val cases = names(Event::class.sealedSubclasses)
    val nested = names(Event::class.nestedClasses)
    val compatible = typeOf<Export>().isSubtypeOf(typeOf<Stream<List<Number?>>>())
    println("stream.hierarchy|$direct|$generic|$shared|$parent|$raw|$interfaces|$cases|$nested|$compatible")
}
