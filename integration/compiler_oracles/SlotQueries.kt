package boundary

@Axis
class Guest

fun main() {
    val axis = Guest::class.annotations.filterIsInstance<Axis>().single()
    val element = axis.type.java.componentType?.simpleName
    val known = Shelf::class.members.single { it.name == "visible" }.name
    val overloaded = try {
        Shelf::class.members.single { it.name == "read" }.name
    } catch (_: IllegalArgumentException) {
        "ambiguous"
    }
    println("binary.slots|$element|$known|$overloaded")
}
