package boundary

import external.Library
import external.Marker
import kotlin.reflect.full.allSuperclasses
import kotlin.reflect.full.allSupertypes
import kotlin.reflect.full.companionObject
import kotlin.reflect.full.companionObjectInstance

class Sentinel
object Key
class Host {
    internal companion object Address
}
class Joined : Library(), Marker
interface Path<T>
open class Node<T> : Path<List<T>>
class End : Node<Int>()

fun main() {
    val key = Key::class.objectInstance === Key
    val token = Host::class.companionObject == Host.Address::class
    val handle = Host::class.companionObjectInstance === Host.Address
    val classes = Joined::class.allSuperclasses.toList() == listOf(Library::class, Any::class, Marker::class)
    val types = End::class.allSupertypes.toList() == listOf(
        kotlin.reflect.typeOf<Node<Int>>(),
        kotlin.reflect.typeOf<Path<List<Int>>>(),
        kotlin.reflect.typeOf<Any>(),
    )
    println("compatibility.links|$key|$token|$handle|$classes|$types|${Access().levels()}")
}

open class Access {
    protected class Extension
    private class Detail

    fun levels() = listOf(
        Host::class.visibility,
        Host.Address::class.visibility,
        Extension::class.visibility,
        Detail::class.visibility,
    )
}
