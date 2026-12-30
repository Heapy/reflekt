package boundary

import external.ColumnLabel
import external.Header
import kotlin.reflect.KClass
import kotlin.reflect.KMutableProperty

@Header
class Ledger @Header([ColumnLabel(["start"], Long::class)]) constructor(
    @param:Header([ColumnLabel(["input"], String::class)])
    @property:Header([ColumnLabel(["title"], Array<String>::class)])
    @get:Header
    @set:Header([ColumnLabel(["write"], Array<Int>::class)])
    @setparam:Header([ColumnLabel(["output"], Array<Byte>::class)])
    var title: String,
) {
    @Header([ColumnLabel(["fetch"], Int::class)])
    fun lookup(@Header key: String) = title + key
}

private fun List<Annotation>.fields() = this.filterIsInstance<Header>().flatMap { header ->
    header.fields.map { column -> column.aliases.joinToString("/") + "=" + column.type.java.typeName }
}

private fun describe(owner: KClass<*>): String {
    val ctor = owner.constructors.single()
    val members = owner.members
    val title = members.single { it.name == "title" } as KMutableProperty<*>
    val lookup = members.single { it.name == "lookup" }
    val setter = title.setter
    return listOf(
        owner.annotations, ctor.annotations, ctor.parameters.last().annotations,
        title.annotations, title.getter.annotations, setter.annotations,
        setter.parameters.last().annotations, lookup.annotations, lookup.parameters.last().annotations,
    ).joinToString("|") { it.fields().toString() }
}

fun main() {
    println("headers|" + describe(Ledger::class))
}
