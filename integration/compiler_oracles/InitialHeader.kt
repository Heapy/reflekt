package external

annotation class Header(val channel: String = "web", val count: Int = 1)

object Formatter {
    fun render(header: Header) = "old:${header.channel}:${header.count}"
}
