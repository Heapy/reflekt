package cases

import kotlin.reflect.full.declaredMembers

private val edgeReads = mutableListOf<String>()

enum class EdgeArgument { YES; init { edgeReads += "argument" } }
enum class EdgeFixed { YES; init { edgeReads += "fixed" } }
enum class EdgeLocal { YES; init { edgeReads += "local" } }
annotation class ReadEdgeArgument(val mark: EdgeArgument = EdgeArgument.YES)
annotation class ReadEdgeFixed(val mark: EdgeFixed = EdgeFixed.YES)
annotation class ReadEdgeLocal(val mark: EdgeLocal = EdgeLocal.YES)
@ReadEdgeArgument class EdgeInput
@ReadEdgeFixed class EdgeOther
@ReadEdgeLocal class EdgeOwn

interface EdgeGeneric<T> { fun choose(value: T) }
interface EdgeDirect { fun choose(value: EdgeOther) }

abstract class EdgeOverloads : EdgeDirect, EdgeGeneric<EdgeInput> {
    fun choose(value: EdgeOwn) = value
}

enum class EdgeFirst { YES; init { edgeReads += "first" } }
enum class EdgeSecond { YES; init { edgeReads += "second" } }
annotation class ReadEdgeFirst(val mark: EdgeFirst = EdgeFirst.YES)
annotation class ReadEdgeSecond(val mark: EdgeSecond = EdgeSecond.YES)
@ReadEdgeFirst class EdgeLeft
@ReadEdgeSecond class EdgeRight

interface EdgeA
interface EdgeB
class EdgeBounds {
    fun <T> choose(value: EdgeLeft, item: T) where T : EdgeA, T : EdgeB = value to item
    fun <T> choose(value: EdgeRight, item: T) where T : EdgeB, T : EdgeA = value to item
}

enum class EdgeNested { YES; init { edgeReads += "nested" } }
enum class EdgeLast { YES; init { edgeReads += "last" } }
annotation class ReadEdgeNested(val mark: EdgeNested = EdgeNested.YES)
annotation class ReadEdgeLast(val mark: EdgeLast = EdgeLast.YES)
@ReadEdgeNested class EdgeElement
@ReadEdgeLast interface EdgeTail
interface EdgeContainer<T>
class EdgeProperty : EdgeContainer<List<Array<EdgeElement>>>, EdgeTail, Comparable<EdgeProperty> {
    val size = 1
    override fun compareTo(other: EdgeProperty) = size.compareTo(other.size)
}

fun compareInheritedOverloads() {
    check(EdgeOverloads::class.declaredMembers.count { it.name == "choose" } == 1)
    println("case inherited-overloads declared $edgeReads")
    check(EdgeOverloads::class.members.count { it.name == "choose" } == 3)
    println("case inherited-overloads merged $edgeReads")
    edgeReads.clear()
    check(EdgeBounds::class.members.count { it.name == "choose" } == 2)
    println("case inherited-overloads bounds $edgeReads")
    edgeReads.clear()
    check(EdgeProperty()::size.getter.parameters.isEmpty())
    println("case inherited-overloads property $edgeReads")
}
