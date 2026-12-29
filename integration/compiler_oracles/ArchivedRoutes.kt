package boundary

import external.ArchivedContract
import external.PayloadKind
import kotlin.reflect.KClass
import kotlin.reflect.KProperty

abstract class Mailbox : ArchivedContract

private fun List<Annotation>.payload() =
    filterIsInstance<PayloadKind>().joinToString("+") {
        it.type.java.typeName.removePrefix("java.lang.")
    }.ifEmpty { "-" }

fun main() {
    val members = Mailbox::class.members
    val columns = members.filterIsInstance<KProperty<*>>().map {
        it.name + ":" + it.annotations.payload() + "/" + it.getter.annotations.payload()
    }.sorted()
    val routes = members.filter { it.name == "accept" }.map {
        val parameter = it.parameters.last()
        val argument = parameter.type.arguments.single().type?.classifier as? KClass<*>
        argument?.simpleName + ":" + it.annotations.payload() + "/" + parameter.annotations.payload() + ":" + it.isAbstract
    }.sorted()
    println("archive.routes|$columns|$routes")
}
