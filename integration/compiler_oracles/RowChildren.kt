package boundary

interface Marker
class Methods : Actions()
class Properties : Fields()
class Complete : Included(), Marker

// A relay delegates to another owner and needs complete declarations in each requested category.
open class MethodRelay : Included() {
    private inline fun <reified T> check(value: Any) = value is T
}
open class PropertyRelay : Included() {
    private val String.suffix get() = 1
}
class MethodLeaf : MethodRelay()
class PropertyLeaf : PropertyRelay()
