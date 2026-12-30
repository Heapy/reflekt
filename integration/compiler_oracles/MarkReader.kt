package boundary

import external.*

annotation class Update(val policy: Write = Write())
annotation class Caption(val text: String)

class Record {
    @Read fun read() = key

    @get:Caption("key")
    val key = "alpha"
}

class Draft {
    fun edit(@Update text: String) { message = text }

    @setparam:Caption("body")
    var message = ""
}

fun main() {
    val record = Record()
    val draft = Draft()
    val read = Record::class.members.single { it.name == "read" }
    val edit = Draft::class.members.single { it.name == "edit" }
    val key = read.call(record) as String
    edit.call(draft, key)
    val getter = record::key.getter
    val setter = draft::message.setter
    val before = State.events.toList()
    val label = getter.annotations.filterIsInstance<Caption>().map { it.text }
    val first = State.events.toList()
    val body = setter.parameters.single().annotations.filterIsInstance<Caption>().map { it.text }
    val both = State.events.toList()
    val source = read.annotations.filterIsInstance<Read>().single()
    val target = edit.parameters.last().annotations.filterIsInstance<Update>().single().policy
    println("release|${draft.message}:$before|$label:$first|$body:$both|${Presenter.describe(source, target)}")
}
