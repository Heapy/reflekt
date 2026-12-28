package boundary

import io.heapy.reflekt.portable.catalogOf
import kotlin.reflect.full.isSubclassOf

annotation class Badge

@Badge interface Edit : MutableList<Int>
interface Plain : List<Int>
interface Nested : Edit
@Badge class Idle

fun main(args: Array<String>) {
    if (args.single() == "oracle") {
        val roots = listOf(List::class, Edit::class, Plain::class, Nested::class, Idle::class)
        val mutable = roots.filter { it != MutableList::class && it.isSubclassOf(MutableList::class) }
        val immutable = roots.filter { it != List::class && it.isSubclassOf(List::class) }
        val tagged = roots.filter { root -> root.annotations.any { it is Badge } }.map { it.simpleName }
        val first = mutable.map { it.simpleName }
        val second = immutable.map { it.simpleName }
        println("portable.views|$first|$second|$tagged|$tagged")
        return
    }
    val literal = catalogOf(List::class, Edit::class, Plain::class, Nested::class, Edit::class, Idle::class)
        .subtypesOf(MutableList::class).map { it.type.simpleName }
    val selected = catalogOf(List::class, Edit::class, Plain::class, Nested::class, Edit::class, Idle::class)
        .annotatedWith(Badge::class).map { it.type.simpleName }
    val saved = catalogOf(List::class, Edit::class, Plain::class, Nested::class, Edit::class, Idle::class)
    val read = saved.subtypesOf(List::class).map { it.type.simpleName }
    val tagged = saved.annotatedWith(Badge::class).map { it.type.simpleName }
    println("portable.views|$literal|$read|$selected|$tagged")
}
