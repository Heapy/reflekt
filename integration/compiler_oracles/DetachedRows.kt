package boundary

import kotlin.reflect.KCallable
import kotlin.reflect.full.memberFunctions
import kotlin.reflect.full.memberProperties

private annotation class InternalTag

// Only the children have providers. The ordinary rows are safe to generate there.
open class Records {
    val items: List<*> = emptyList<String>()
    var index: Map<String, List<Int?>> = emptyMap()
    fun <T> select(input: List<T>): T? where T : Number, T : Comparable<T> = input.firstOrNull()
    fun version() = 1
}

open class Methods {
    @InternalTag fun open() = 1
}

open class Arguments {
    fun close(@InternalTag code: Long) = code
}

open class Fields {
    @InternalTag val id = 1
}

open class Accessors {
    @get:InternalTag val label = "title"
}

open class Updates {
    @set:InternalTag var title = "draft"
}

class Catalog : Records()
class Service : Methods()
class Shutdown : Arguments()
class Form : Fields()
class Display : Accessors()
class Editor : Updates()

private fun names(items: Collection<KCallable<*>>) = items.map { it.name }.sorted()

fun main() {
    val actions = names(Catalog::class.memberFunctions)
    val entries = names(Catalog::class.memberProperties)
    val methods = names(Service::class.memberFunctions)
    val arguments = names(Shutdown::class.memberFunctions)
    val fields = names(Form::class.memberProperties)
    val readers = names(Display::class.memberProperties)
    val writers = names(Editor::class.memberProperties)
    println("catalog.inherited|$actions|$entries|$methods|$arguments|$fields|$readers|$writers")
}
