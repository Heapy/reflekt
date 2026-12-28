package contract

class First { class Nested }
internal class Outer { class Concealed }
private class Secret

fun simple() = 0
fun <T> identity(value: T) = value
inline fun <reified T> checkType(value: Any) = value is T
internal fun internalCall() = 1
private fun hidden() = 2

val recorded = 1
val String.start get() = first()
var active = 2
var guarded = 3
    private set
val delegated by lazy { "value" }
internal val restricted = "text"
private val invisible = 4
val <T> List<T>.front get() = first()
