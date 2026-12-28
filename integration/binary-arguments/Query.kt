package query
import literals.*
import kotlin.reflect.KMutableProperty
import kotlin.reflect.KProperty
import kotlin.reflect.KVariance
import kotlin.reflect.full.findAnnotations
class Plain : Parent()
fun binaryArguments(): String {
    val members = Plain::class.members
    val method = members.single { it.name == "tagged" && it.parameters.size == 3 }
    val ref = method.annotations.filterIsInstance<Ref>().single()
    fun List<Annotation>.box() = filterIsInstance<Box>().single().nested.single().java.name
    val property = members.single { it.name == "message" } as KProperty<*>
    val single = members.single { it.name == "tagged" && it.parameters.size == 2 &&
        it.parameters.last().type.classifier == String::class }
    val bridge = members.single { it.name == "bridge" }
    val routes = members.filter { it.name == "route" }.sortedBy { it.parameters.last().name }
    val payloads = members.filter { it.name == "payload" }.map { it as KMutableProperty<*> }
        .sortedBy { it.parameters.last().type.arguments.single().variance != KVariance.IN }
    val names = listOf(ref.kind.java.name, ref.other.nested.single().java.name) +
        ref.values.map { it.java.name } + method.parameters.drop(1).map { it.annotations.box() } +
        members.filter { it.name == "tagged" && it.parameters.size == 2 }
            .sortedBy {
                val type = it.parameters.last().type
                when (type.classifier) {
                    Int::class -> if (type.isMarkedNullable) 2 else 1
                    String::class -> 3
                    else -> 4
                }
            }
            .map { it.annotations.box() } +
        members.single { it.name == "convert" }.annotations.box() +
        single.findAnnotations<Mark>().map { it.target.java.name } +
        members.single { it.name == "annotated" }.annotations.box() +
        (members.single { it.name == "annotated" } as KProperty<*>).getter.annotations.box() +
        property.annotations.box() + property.getter.annotations.box() +
        bridge.parameters.drop(1).map { it.annotations.box() } +
        listOf("input", "text").flatMap { name ->
            val fn = members.single { it.name == name }
            listOf(fn.annotations.box(), fn.parameters.last().annotations.box())
        } + listOf("join", "raw", "boxed").map { name -> members.single { it.name == name }.annotations.box() } +
        routes.map { it.annotations.box() } +
        payloads.flatMap {
            listOf(it.annotations.box(), it.getter.annotations.box(), it.setter.annotations.box(),
                it.setter.parameters.last().annotations.box())
        }
    return names.joinToString()
}
