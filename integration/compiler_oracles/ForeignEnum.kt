package kotlinx.reflect.lite.foreign

enum class Shade {
    BLUE;

    fun pigment() = 7
}

class Anchor

fun main() {
    val value = Shade.BLUE.pigment()
    val anchor = Anchor::class.isFinal
    println("enum.foreign|$value|$anchor")
}
