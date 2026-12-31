package boundary

import kotlin.reflect.KClass
import kotlin.reflect.KParameter
import kotlin.reflect.full.declaredMemberFunctions
import kotlin.reflect.typeOf

interface Shelf<E : CharSequence> {
    fun view(
        items: Iterable<E>, group: Collection<E?>?, rows: List<E?>, keys: Set<E>, byKey: Map<E, E?>,
        entry: Map.Entry<E, E?>, cursor: Iterator<E>, index: ListIterator<E>,
    ): List<E?>

    fun edit(
        items: MutableIterable<E>, group: MutableCollection<E?>?, rows: MutableList<E?>, keys: MutableSet<E>,
        byKey: MutableMap<E, E?>, entry: MutableMap.MutableEntry<E, E?>, cursor: MutableIterator<E>,
        index: MutableListIterator<E>,
    ): MutableList<E?>

    fun copy(items: List<String>): MutableList<String>
    fun missing(empty: Nothing?): Void?
}

private fun inspect(owner: KClass<*>) {
    val methods = owner.declaredMemberFunctions.associateBy { it.name }
    val element = owner.typeParameters.single()
    fun types(name: String) = methods.getValue(name).run {
        this.parameters.filter { it.kind == KParameter.Kind.VALUE }.map { it.type } + this.returnType
    }
    val read = types("view")
    val write = types("edit")
    // Each pair shares a JVM classifier but must retain distinct Kotlin types.
    val pairs = read.zip(write).map { (a, b) ->
        when {
            a.classifier != b.classifier -> "classifier"
            a.arguments != b.arguments -> "arguments"
            a == b || b == a -> "same"
            else -> "distinct"
        }
    }
    val shape = read.map { type ->
        val name = (type.classifier as? KClass<*>)?.simpleName
        val arguments = type.arguments.joinToString(",", "<", ">") { arg ->
            val t = arg.type
            if (t == null || t.classifier != element) "*" else if (t.isMarkedNullable) "E?" else "E"
        }
        "$name$arguments" + if (type.isMarkedNullable) "?" else ""
    }
    val result = listOf(read, write).map { it.last() == it[2] }
    val updates = types("copy").map { it == typeOf<MutableList<String>>() }
    val bottom = types("missing").map { it == typeOf<Void?>() }
    println("collection.views|$pairs|$shape|$result|${(read + write).toSet().size}|$updates|$bottom")
}

fun main() = inspect(Shelf::class)
