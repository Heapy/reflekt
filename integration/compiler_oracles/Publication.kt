package boundary

fun withdraw() {
    Journal.note("withdraw")
}

object Journal {
    val events = mutableListOf<String>()

    fun note(event: String): String {
        events += event
        return event
    }
}

private val ready = Journal.note("file")

fun publish(item: String = Journal.note("default")) = Journal.note("send-$item")
