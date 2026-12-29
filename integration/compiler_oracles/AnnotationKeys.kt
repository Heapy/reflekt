package boundary

import boundary.Container.Columns
import kotlin.reflect.KClass

class Container {
    class Entry
    annotation class Columns(val value: Array<KClass<*>>, val inputs: Array<KClass<*>>)
}

annotation class Samples(val value: Array<KClass<*>>)

@Columns([Container.Entry::class, IntArray::class], [String::class])
@Samples([String::class])
class First

@Columns([Container.Entry::class, IntArray::class], [String::class])
class Same

@Columns([IntArray::class, Container.Entry::class], [String::class])
class Reversed

private fun columns(type: KClass<*>) = type.annotations.filterIsInstance<Columns>().single()

fun main() {
    val first = columns(First::class)
    val peer = columns(Same::class)
    val other = columns(Reversed::class)
    val direct = Columns(arrayOf(Container.Entry::class, IntArray::class), arrayOf(String::class))
    val reverse = Columns(arrayOf(IntArray::class, Container.Entry::class), arrayOf(String::class))
    val routes = mapOf(first to "first", other to "other")
    val lookup = listOf(peer, direct, other).map { routes[it] }
    val equal = listOf(first == peer, peer == first, first == direct, direct == first, first == other)
    val hashes = listOf(first to direct, peer to direct, other to reverse).map { (a, b) -> a.hashCode() == b.hashCode() }

    // JVM annotations may list members in either order. Nested names became canonical on JDK 19.
    val owner = if (Runtime.version().feature() < 19) "boundary.Container\$" else "boundary.Container."
    val members = listOf("value={${owner}Entry.class, int[].class}", "inputs={java.lang.String.class}")
    val text = first.toString()
    val spelling = listOf(members, members.reversed()).any {
        text == it.joinToString(", ", "@${owner}Columns(", ")")
    }
    val single = First::class.annotations.filterIsInstance<Samples>().single().toString()
    val unnamed = single == "@boundary.Samples({java.lang.String.class})"
    first.value[0] = String::class
    first.inputs[0] = Long::class
    println("annotations.keys|$lookup|$equal|$hashes|$spelling|$unnamed|${routes[first]}|${first == direct}")
}
