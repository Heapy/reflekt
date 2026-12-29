package shared

annotation class Mark(val value: String)

open class WriterParent {
    @Mark("method") @get:Mark("read") @set:Mark("write") @setparam:Mark("input")
    var status = "initial"
        protected set(replacement) { field = replacement.uppercase() }
}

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

interface Rule {
    @Mark("rule-v2") fun ping(): Int
    @Mark("contract-v2") val value: Int
}
open class Implementation {
    @Mark("base-v2") fun ping() = 1
    @Mark("get-v2") val value get() = 2
}
open class Incomplete {
    @Mark("extra-v2") fun ping() = 3
    @Mark("prop-v2") val value get() = 4
    private inline fun <reified T> hidden() = T::class
}

interface First {
    @Mark("first-v2") @get:Mark("first-get-v2") val items: List<String>
    @Mark("first-v2") fun lookup(@Mark("first-arg-v2") id: Int): String
}
interface Second {
    @Mark("second-v2") @get:Mark("second-get-v2") val items: List<Any>
    @Mark("second-v2") fun lookup(@Mark("second-arg-v2") key: Int): String?
}
interface Indirect : Second

interface Mapper<T> {
    @Mark("map-v2") fun map(@Mark("input-v2") value: T): T
    @Mark("label-v2")
    @get:Mark("bridge-v2")
    @set:Mark("save-v2")
    @setparam:Mark("slot-v2")
    var item: T
}
open class ConcreteMapper {
    @Mark("method-v2") fun map(@Mark("arg-v2") value: String): String = value
    @Mark("property-v2")
    @get:Mark("reader-v2")
    @set:Mark("writer-v2")
    @setparam:Mark("new-v2")
    var item = "result"
}

interface Projected<M, R> {
    @Mark("items-v2") @get:Mark("items-get-v2") val items: M
    @Mark("lookup-v2") fun lookup(@Mark("input-v2") key: Int): R
}

interface WideResult<out T> {
    @Mark("wide-v2") val item: T
    @Mark("wide-v2") fun fetch(): T
}
interface NarrowResult<out T> {
    @Mark("narrow-v2") val item: T
    @Mark("narrow-v2") fun fetch(): T
}
interface Packet<out T>

open class FunctionBase {
    val kept = 1
    fun old() = 1
    inline fun <reified T> find() = T::class
}
open class PropertyBase {
    fun kept() = 1
    inline val <reified T> T.marker: String get() = T::class.toString()
}
open class PrivateBase {
    private inline fun <reified T> hidden() = T::class
    fun after() = 2
}

open class EvolvingBase {
    open fun other() = 0
    internal open fun read(key: String) = key
}
interface EvolvingPort {
    fun anchor()
    fun read(key: String): String
}

open class IntersectionBase {
    var label = "v2"
    var projected = "base"
    infix operator fun plus(arg: Int) = arg
    fun minus(arg: Int) = arg
    inline fun applyAll(block: () -> Int) = block()
    external fun nativeCall(): Int
}

open class EvolvingInput<T> {
    open fun pick(value: T): T = value
}
