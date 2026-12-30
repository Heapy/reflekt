package boundary

private annotation class Action

class Menu(val label: String) {
    fun open() = label
}

open class Counter(val id: Int) {
    private inline fun <reified T> hidden(value: Any) = value is T
    @Action fun scan() = id
}

class Register : Counter(7)

open class Caption(@get:Action val text: String) {
    private val String.preview get() = length
    fun read() = text
}

class Title : Caption("heading")

open class Filters {
    inline fun <reified T> choose(value: Any) = value is T
    val enabled = true
}

class Search : Filters() {
    fun count() = 2
}
