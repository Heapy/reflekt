package shared

annotation class Mark(val value: String)

object Trace { val events = mutableListOf<String>() }

interface Mix { fun marker() = "mix" }

open class Parent<T> : Mix {
    var mode = 2
    @Mark("fresh") val label: String get() = "fresh"
    open fun optional(num: Int = 17) = num + 2
    fun foo() = 0
    open fun own() = "parent"
    open fun convert(@Mark("input") value: T): T = value
    private fun excluded() = 0

    @Mark("late") val late get() = 2
    val delegated: Int by lazy { 23 }
    @get:Mark("getter") @set:Mark("setter") @setparam:Mark("value") var store = 11
    @Mark("hidden") protected fun hidden() = 0
    @Mark("extra") internal fun extra() = 1
    @Mark("nested") fun nested(value: List<T?>): List<T?> = value
    @Mark("extension") val String.decorate get() = this + "!"
    @Mark("extension") fun String.announce() = "hello:$this"
    var String.extensionVar: Int
        get() = mode + length
        set(value) { mode = value - length }
    fun wide(a: String, b: String, c: String) = a + b + c
    @Mark("added") fun added(number: Int = 7.also { Trace.events += "default" }): Int {
        Trace.events += "target"
        return number + 2
    }
    fun fail(): String = error("target")
    fun foo(arg: Int) = arg + 2
    @Mark("generic") fun generic(value: T): T = value
    fun <U : T> bounded(value: U): U = value
    suspend fun delayed(value: Int = 31) = value
    fun many(vararg values: Int) = values.sum()
}

open class Parent2 : Parent<String>()

interface DiamondRoot {
    @Mark("root") fun diamond(value: String) = "root-2:$value"
    @Mark("root-2") val jewel get() = "root-2"
}
interface DiamondLeft : DiamondRoot
interface DiamondRight : DiamondRoot {
    @Mark("right") override fun diamond(value: String) = "right-2:$value"
    @Mark("right-2") override val jewel get() = "right-2"
}

interface AbstractRoot {
    @Mark("abstract") fun required(): String
    @Mark("abstract") val record: String
}
interface AbstractLeft : AbstractRoot
interface Implemented : AbstractRoot {
    @Mark("concrete") override fun required() = "impl-2"
    @Mark("concrete") override val record get() = "impl-2"
}

interface Protocol {
    @Mark("contract-2") fun fixed(): String
    @Mark("contract-2") fun opened(@Mark("contract") value: String): String
    @Mark("contract-2") val state: String
}
open class Solid {
    @Mark("solid-2") fun fixed() = "solid-2"
    @Mark("solid-2") open fun opened(@Mark("solid") value: String) = "opened-2:$value"
    @Mark("solid-2") val state get() = "solid-2"
    private fun secret() = "secret-2"
    @JvmName("same") fun text(value: String) = "text-2:$value"
    @JvmName("same") fun number(value: Int) = "number-2:$value"
    @JvmName("numbers") fun items(values: List<Int>) = "numbers-2:$values"
    @JvmName("strings") fun items(values: List<String>) = "strings-2:$values"
}
interface Evolving {
    @Mark("marker") fun feature() = "new"
    val fresh get() = "new-prop"
}

open class KotlinParent {
    fun foo() = 1
    fun foo(value: Int) = value
    fun added() = 7
    val current get() = 12
}

interface ReceiverArgument<T> {
    val handler: T
    val certain: T & Any
    fun pass(callback: T): T
    val transform: T.(Int) -> T
    val nested: List<T.(Int) -> T>
    fun <U> certainPair(x: Pair<String.(Int) -> Unit, U & Any>): Pair<String.(Int) -> Unit, U & Any>
}
