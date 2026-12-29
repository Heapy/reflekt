package boundary

import kotlin.reflect.KClass
import kotlin.reflect.KType
import kotlin.reflect.KTypeParameter
import kotlin.reflect.full.allSuperclasses
import kotlin.reflect.full.allSupertypes
import kotlin.reflect.full.superclasses

class Sentinel
interface Transport<T>
interface Retry
open class Packet<T> : Transport<List<T?>>, Retry
class Delivery : Packet<Int>()

sealed interface Reply {
    class Accepted : Reply
    private class Deferred : Reply
}

private fun label(token: Any?): String = when (token) {
    is KClass<*> -> token.simpleName ?: "anonymous"
    is KTypeParameter -> token.name
    is KType -> {
        val fields = token.arguments
        val args = if (fields.isEmpty()) "" else fields.joinToString(",", "<", ">") { label(it.type) }
        label(token.classifier) + args + if (token.isMarkedNullable) "?" else ""
    }
    else -> "*"
}

private fun labels(items: Collection<*>) = items.map(::label).sorted()

fun main() {
    val types = labels(Packet::class.supertypes)
    val raw = labels(Packet::class.superclasses)
    val parent = labels(Delivery::class.superclasses)
    val concrete = labels(Delivery::class.allSupertypes)
    val all = labels(Delivery::class.allSuperclasses)
    val nested = labels(Reply::class.nestedClasses)
    val cases = labels(Reply::class.sealedSubclasses)
    println("packet.edges|$types|$raw|$parent|$concrete|$all|$nested|$cases")
}
