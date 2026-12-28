package boundary

import io.heapy.reflekt.Reflekt
import kotlin.reflect.full.isSubtypeOf
import kotlin.reflect.full.memberProperties
import kotlin.reflect.typeOf

fun main(args: Array<String>) {
    val oracle = args.single() == "oracle"
    // The DSL requires one assignable signature. Kotlin overload resolution can choose a more specific one.
    val narrow = if (oracle) {
        val choices = Destination::class.constructors.filter {
            typeOf<String>().isSubtypeOf(it.parameters.single().type)
        }
        if (choices.size == 2) "ambiguous" else "unexpected"
    } else try {
        Reflekt.constructor<Destination, (String) -> Destination>()("code").code
    } catch (failure: IllegalArgumentException) {
        if (failure.message?.startsWith("Expected one public constructor") != true) throw failure
        "ambiguous"
    }
    val wide: (CharSequence) -> Destination =
        if (oracle) ::Destination else Reflekt.constructor<Destination, (CharSequence) -> Destination>()
    val shape = Parcel::class.annotations.filterIsInstance<Shape>().single().type.java.name
    val nested = Tree::class.nestedClasses.mapNotNull { it.simpleName }.sorted()
    val sealed = Tree::class.sealedSubclasses.mapNotNull { it.simpleName }.sorted()
    val value = Destination::class.memberProperties.single().get(wide("code"))
    println("module.queries|$shape|$nested|$sealed|$narrow|$value")
}
