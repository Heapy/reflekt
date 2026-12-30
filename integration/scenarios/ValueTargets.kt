package cases.valueslots

object ValueEvents {
    val trace = arrayListOf<String>()
    fun mark(name: String): Int {
        trace += name
        return trace.size
    }
}

private val loaded = ValueEvents.mark("file")
fun withValueDefault(first: Int = ValueEvents.mark("default"), key: Id): Int =
    first + key.value + ValueEvents.mark("method")

class ColdValue(first: Int = ValueEvents.mark("default"), key: Id) {
    companion object { init { ValueEvents.mark("class") } }
    val result = first + key.value + ValueEvents.mark("body")
}
