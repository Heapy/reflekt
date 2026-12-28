package kotlinx.reflect.lite

class KAction {
    operator fun invoke(): Int = 1
    override fun equals(other: Any?) = this === other
    override fun hashCode() = 17
    override fun toString() = "action"
}

fun KAction.invoke(delta: Int): Int = delta + 2
private fun KAction.bonus(): Int = 8

fun main() {
    val action = KAction()
    val anchor = KAction::class.isFinal
    val dispatch = action.invoke()
    val extension = action.invoke(3)
    val hidden = action.bonus()
    val same = action.equals(action)
    val hash = action.hashCode()
    val label = action.toString()
    println("dispatch.calls|$anchor|$dispatch|$extension|$hidden|$same|$hash|$label")
}
