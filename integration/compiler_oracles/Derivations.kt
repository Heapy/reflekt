package boundary

import external.Library
import external.Marker
import kotlin.reflect.full.declaredMemberProperties
import kotlin.reflect.full.memberFunctions
import kotlin.reflect.full.memberProperties

open class Trunk(val group: Int = 0) : Library()
class Leaf(val item: Int) : Trunk(), Marker
class Tagged(val item: Int) : Marker
class Local(val item: Int)
class Task(val item: Int) : Runnable {
    override fun run() = Unit
}

fun main() {
    val inherited = Leaf::class.memberProperties.map { it.name }.sorted()
    val own = Leaf::class.declaredMemberProperties.map { it.name }
    val tag = Tagged::class.memberProperties.map { it.name }
    val simple = Local::class.memberProperties.map { it.name }
    val platform = Task::class.memberFunctions.map { it.name }.sorted()
    val branch = Branch::class.memberProperties.map { it.name }.sorted()
    println("derivations.links|$inherited|$own|$tag|$simple|$platform|$branch")
}

class Branch : Trunk()
