package boundary

private val events = mutableListOf<String>()

enum class Action {
    SEND;

    init { events += "method" }
}

enum class Group {
    STAFF;

    init { events += "constructor" }
}

enum class Flag {
    STAR;

    init { events += "input" }
}

annotation class Permissions(val actions: Array<Action> = [Action.SEND])
annotation class Allowed(val permissions: Permissions = Permissions())
annotation class Owned(val group: Group)
annotation class Tagged(val flag: Flag)
annotation class Caption(val text: String)

class Inbox @Owned(Group.STAFF) constructor() {
    @Allowed fun send(value: String) = value.uppercase()

    @get:Caption("read")
    var label = "old"
}

class Outbox {
    fun mark(@Tagged(Flag.STAR) item: String) = item.length

    @setparam:Caption("write")
    var label = "new"
}

fun main() {
    val inbox = Inbox::class.constructors.single().call()
    val outbox = Outbox()
    val send = Inbox::class.members.single { it.name == "send" }
    val mark = Outbox::class.members.single { it.name == "mark" }
    val sent = send.call(inbox, "ok")
    val marked = mark.call(outbox, "abc")
    val getter = inbox::label.getter
    val setter = outbox::label.setter
    val before = events.toList()
    val read = getter.annotations.filterIsInstance<Caption>().map { it.text }
    val loaded = events.toList()
    val write = setter.parameters.single().annotations.filterIsInstance<Caption>().map { it.text }
    val tagged = events.toList()
    setter.call(getter.call())
    val actions = send.annotations.filterIsInstance<Allowed>().flatMap { it.permissions.actions.toList() }
    val flags = mark.parameters.last().annotations.filterIsInstance<Tagged>().map { it.flag }
    println("mail|$sent:$marked:$before|$read:$loaded|$write:$tagged|${outbox.label}:$actions:$flags:$events")
}
