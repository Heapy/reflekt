package external

object State {
    val events = mutableListOf<String>()
}

enum class Audit {
    QUERY;

    init { State.events += "read" }
}

enum class Grant {
    EDIT;

    init { State.events += "write" }
}

annotation class Read(val audit: Audit = Audit.QUERY)
annotation class Write(val grants: Array<Grant> = [Grant.EDIT])

object Presenter {
    fun describe(read: Read, write: Write): String = "${read.audit}:${write.grants.toList()}"
}
