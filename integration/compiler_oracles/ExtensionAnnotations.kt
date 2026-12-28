package boundary

import external.AnnotatedExtensions
import external.Role
import kotlin.reflect.*

abstract class Endpoints : AnnotatedExtensions

private fun List<Annotation>.roles() = filterIsInstance<Role>().joinToString("+") {
    it.name + ":" + it.type.java.typeName.removePrefix("java.lang.")
}.ifEmpty { "-" }

private fun KCallable<*>.slots() = annotations.roles() + parameters.map {
    "${it.kind}:${it.name}=${it.annotations.roles()}"
}

fun main() {
    val members = Endpoints::class.members
    // A missing receiver annotation must stay empty even when the first context slot is annotated.
    val routes = members.filter { it.name == "route" }.map { it.slots() }.sorted()
    val empty = members.singleOrNull { it.name == "empty" } as? KProperty<*>
    val entry = members.singleOrNull { it.name == "entry" } as? KMutableProperty<*>
    println("extension.annotations|$routes|${empty?.getter?.slots()}|" +
        "${entry?.getter?.slots()}|${entry?.setter?.slots()}")
}
