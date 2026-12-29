package boundary

class Packet(
    val key: String = try {
        Journal.note("key")
    } finally {
        Journal.note("done")
    },
    val label: String = run { Journal.note("$key-label") },
) {
    companion object {
        init { Journal.note("class") }
    }

    init { Journal.note("body") }
}

fun main() {
    val send = ::publish
    val build = ::Packet
    val before = Journal.events.toList()
    val automatic = send.callBy(emptyMap())
    val explicit = send.callBy(mapOf(send.parameters.single() to "user"))
    val first = build.callBy(emptyMap())
    val second = build.callBy(mapOf(build.parameters.first() to "next"))
    println("publish.order|$before|$automatic|$explicit|${first.label}|${second.label}|${Journal.events}")
}
