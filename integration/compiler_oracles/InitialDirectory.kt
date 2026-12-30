package external

object State {
    val events = mutableListOf<String>()
}

open class Transport
interface Channel {
    fun send(): String
}
class Format
