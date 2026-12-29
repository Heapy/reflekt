package boundary

class Table {
    val code = 17
    fun read() = 23
    inline fun <reified T> lookup(): T? = null
    fun lookup(value: Int) = value
}

class Outside {
    val value = 31
    inline fun <reified T> token(): T? = null
}

fun main() {
    val read = Table::class.members.single { it.name == "read" }
    val code = Table::class.members.single { "code" == it.name }
    val value = Outside::class.members.single { it.name == "value" }
    val duplicate = try {
        Table::class.members.single { it.name == "lookup" }.name
    } catch (_: IllegalArgumentException) {
        "duplicate"
    }
    val visits = mutableListOf<String>()
    val chosen = Table::class.members.single {
        visits += it.name
        it.name == "read"
    }
    println("selection.exact|${read.call(Table())}|${code.call(Table())}|${value.call(Outside())}|" +
        "$duplicate|${chosen.name}|${visits.sorted()}")
}
