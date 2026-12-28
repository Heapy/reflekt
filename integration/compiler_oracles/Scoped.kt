package boundary

import io.heapy.reflekt.Reflekt
import kotlin.reflect.full.companionObjectInstance
import kotlin.reflect.full.declaredMemberFunctions
import kotlin.reflect.full.memberProperties

open class Parent {
    val id = 7
}

interface Tag
interface Uses {
    val required: String
}

class Holder : Parent(), Tag
class Branch : Parent(), Uses {
    override val required = "branch"
}

class Nodes {
    class Child
    companion object Factory
}

class NodesExtra {
    class Skipped
}

class Selected {
    companion object Outside
}

class Lists {
    fun names(input: MutableList<String>): List<String> = input.toList()
    fun letters(input: Set<String>): MutableSet<String> = input.toMutableSet()
    fun channels(input: Collection<String>): MutableCollection<String> = input.toMutableList()
    fun dictionary(input: Map<String, Int>): MutableMap<String, Int> = input.toMutableMap()
    fun stream(input: Iterator<String>): MutableIterator<String> = input.asSequence().toMutableList().iterator()
    fun cursor(input: ListIterator<String>): MutableListIterator<String> = input.asSequence().toMutableList().listIterator()
}

val included = "flags"
var limited = 8
    private set
val delegated by lazy { "ignored" }
fun indexed() = included
fun skipped() = limited

fun main(args: Array<String>) {
    val oracle = args.single() == "oracle"
    val types = if (oracle) listOf(Parent::class, Tag::class, Holder::class, Uses::class, Branch::class,
        Nodes.Child::class, Nodes.Factory::class, Selected::class, Lists::class)
        else Reflekt.types()
    val names = types.mapNotNull { it.simpleName }.sorted()
    val functions = if (oracle) listOf(::indexed) else Reflekt.topLevelFunctions()
    val rows = Branch::class.memberProperties.map { it.name }.sorted()
    val companion = Selected::class.companionObjectInstance === Selected.Outside
    val entries = Lists::class.declaredMemberFunctions.map { it.name }.sorted()
    println("scope.prefix|$names|${functions.map { it.name }.sorted()}|$rows|$companion|$entries")
}
