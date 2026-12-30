package boundary

import external.InternalPaths
import kotlin.reflect.KClass

private annotation class Action

class Menu(val label: String) {
    constructor() : this("root")
    fun open() = label
}

class Shortcut<T> {
    val key: T
    val rank: Int
    constructor(key: T) : this(key, 1)
    constructor(key: T, rank: Int) {
        this.key = key
        this.rank = rank
    }
}

interface ActionGroup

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

open class Toolbar : InternalPaths.Methods() { fun remove() = 3 }
class Nested : Toolbar()
class Panel : InternalPaths.Properties() { val local = 8 }
class Editable : InternalPaths.PublicOverride()
class Reset : InternalPaths.Shadow() { override fun key() = 87 }
class Legacy : InternalPaths.Published()

fun controls(): List<KClass<*>> = listOf(Toolbar::class, Nested::class, Panel::class, Editable::class,
    Reset::class, Legacy::class)
