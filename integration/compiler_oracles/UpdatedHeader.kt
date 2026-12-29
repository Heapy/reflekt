package external

// A release may reorder fields and add a field with a default.
annotation class Header(
    val count: Int = 3,
    val tags: Array<String> = ["stable", "v2"],
    val channel: String = "queue",
)

object Formatter {
    fun render(header: Header): String {
        // Annotation hash codes include every element of the loaded interface.
        val current = Header(count = header.count, channel = header.channel)
        return "${header.channel}:${header.count}:${header.hashCode() == current.hashCode()}"
    }
}
