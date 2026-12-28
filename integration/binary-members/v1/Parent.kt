package shared

annotation class Mark(val value: String)

object Trace { val events = mutableListOf<String>() }

interface Mix

open class Parent<T> : Mix {
    val mode = 1
    @Mark("old") val label: String get() = "old"
    fun optional(num: Int) = num + 1
    fun foo() = 0
    open fun own() = "parent"
    open fun convert(@Mark("input") value: T): T = value
    private fun excluded() = 0
}

open class Parent2 : Parent<String>()

interface DiamondRoot {
    @Mark("root") fun diamond(value: String) = "root-1:$value"
    @Mark("root-1") val jewel get() = "root-1"
}
interface DiamondLeft : DiamondRoot
interface DiamondRight : DiamondRoot {
    @Mark("right") override fun diamond(value: String) = "right-1:$value"
    @Mark("right-1") override val jewel get() = "right-1"
}

interface AbstractRoot {
    @Mark("abstract") fun required(): String
    @Mark("abstract") val record: String
}
interface AbstractLeft : AbstractRoot
interface Implemented : AbstractRoot {
    @Mark("concrete") override fun required() = "impl-1"
    @Mark("concrete") override val record get() = "impl-1"
}

interface Protocol {
    @Mark("contract-1") fun fixed(): String
    @Mark("contract-1") fun opened(@Mark("contract") value: String): String
    @Mark("contract-1") val state: String
}
open class Solid {
    @Mark("solid-1") fun fixed() = "solid-1"
    @Mark("solid-1") open fun opened(@Mark("solid") value: String) = "opened-1:$value"
    @Mark("solid-1") val state get() = "solid-1"
    private fun secret() = "secret-1"
    @JvmName("same") fun text(value: String) = "text-1:$value"
    @JvmName("same") fun number(value: Int) = "number-1:$value"
    @JvmName("numbers") fun items(values: List<Int>) = "numbers-1:$values"
    @JvmName("strings") fun items(values: List<String>) = "strings-1:$values"
}
interface Evolving

open class KotlinParent {
    fun foo() = 1
}

interface ReceiverArgument<T> {
    val handler: T
    val certain: T & Any
    fun pass(callback: T): T
    val transform: (T, Int) -> T
    val nested: List<(T, Int) -> T>
    fun <U> certainPair(x: Pair<String.(Int) -> Unit, U & Any>): Pair<String.(Int) -> Unit, U & Any>
}
