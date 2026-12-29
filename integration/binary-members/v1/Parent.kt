package shared

annotation class Mark(val value: String)

open class WriterParent {
    @Mark("field") @get:Mark("read") @set:Mark("unused")
    var status = "initial"
        private set
}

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

interface Rule {
    @Mark("rule-v1") fun ping(): Int
    @Mark("contract-v1") val value: Int
}
open class Implementation {
    @Mark("base-v1") fun ping() = 1
    @Mark("get-v1") val value get() = 2
}
open class Incomplete {
    @Mark("extra-v1") fun ping() = 3
    @Mark("prop-v1") val value get() = 4
    private inline fun <reified T> hidden() = T::class
}

interface First {
    @Mark("first-v1") @get:Mark("first-get-v1") val items: List<Any>
    @Mark("first-v1") fun lookup(@Mark("first-arg-v1") id: Int): String?
}
interface Second {
    @Mark("second-v1") @get:Mark("second-get-v1") val items: List<String>
    @Mark("second-v1") fun lookup(@Mark("second-arg-v1") key: Int): String
}
interface Indirect : Second

interface Mapper<T> {
    @Mark("map-v1") fun map(@Mark("input-v1") value: T): T
    @Mark("label-v1")
    @get:Mark("bridge-v1")
    @set:Mark("save-v1")
    @setparam:Mark("slot-v1")
    var item: T
}
open class ConcreteMapper {
    @Mark("method-v1") fun map(@Mark("arg-v1") value: String): String = value
    @Mark("property-v1")
    @get:Mark("reader-v1")
    @set:Mark("writer-v1")
    @setparam:Mark("new-v1")
    var item = "result"
}

interface Projected<M, R> {
    @Mark("items-v1") @get:Mark("items-get-v1") val items: M
    @Mark("lookup-v1") fun lookup(@Mark("input-v1") key: Int): R
}

interface WideResult<out T> {
    @Mark("wide-v1") val item: T
    @Mark("wide-v1") fun fetch(): T
}
interface NarrowResult<out T> {
    @Mark("narrow-v1") val item: T
    @Mark("narrow-v1") fun fetch(): T
}
interface Packet<out T>

open class FunctionBase {
    val kept = 1
    fun old() = 1
}
open class PropertyBase { fun kept() = 1 }
open class PrivateBase { fun before() = 1 }

open class EvolvingBase { open fun other() = 0 }
interface EvolvingPort { fun anchor() }

open class IntersectionBase {
    val label = "v1"
    var projected = "base"
    fun plus(arg: Int) = arg
    fun minus(arg: Int) = arg
    inline fun applyAll(block: () -> Int) = block()
    external fun nativeCall(): Int
}

open class EvolvingInput<T> {
    open fun pick(value: Any): Any = value
}
