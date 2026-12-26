// JVM_TARGET: 17
// IGNORE_DEXING

class Outer(val prefix: String) {
    inner class Message(val text: String = prefix) {
        fun show(label: String = prefix, value: String = text) = label + value
    }
}

fun box(): String = Outer("O").Message("K").show()
