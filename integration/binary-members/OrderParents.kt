package raw

@Target(AnnotationTarget.FUNCTION, AnnotationTarget.PROPERTY, AnnotationTarget.PROPERTY_GETTER,
    AnnotationTarget.PROPERTY_SETTER, AnnotationTarget.VALUE_PARAMETER)
annotation class OrderMark(val owner: String)

@Retention(AnnotationRetention.BINARY)
annotation class OrderBinary

interface OrderContract {
    val @receiver:OrderMark("contract-only") String.code: Int
    var @receiver:OrderMark("contract") String.caption: String

    context(@OrderMark("contract-key") key: Int, @OrderMark("contract-id") _: Long)
    @setparam:OrderMark("contract-value")
    var @receiver:OrderMark("contract") String.contextual: String

    context(@OrderMark("contract-key") key: Int)
    val String.unmarked: Int
    context(@OrderMark("contract-key") key: Int)
    fun String.measure(): Int

    @get:OrderBinary @set:OrderBinary @setparam:OrderBinary var binary: Int
    var plain: Int
    @OrderBinary fun binary(value: Int): Int
    fun plain(value: Int): Int

    @OrderMark("contract")
    @get:OrderMark("contract-read")
    val fixed: Int

    @OrderMark("contract")
    @get:OrderMark("contract-read")
    @set:OrderMark("contract-write")
    @setparam:OrderMark("contract-value")
    var label: String

    @OrderMark("contract")
    fun submit(@OrderMark("contract-value") text: String): String
}

open class OrderBase {
    val String.code get() = length
    open var @receiver:OrderMark("base") String.caption: String
        get() = this
        set(@OrderMark("base-value") value) { require(value.isNotEmpty()) }

    context(@OrderMark("base-key") number: Int, @OrderMark("base-id") id: Long)
    var @receiver:OrderMark("base") String.contextual: String
        get() = this + number + id
        set(@OrderMark("base-value") value) { require(value.isNotEmpty()) }

    context(@OrderMark("base-key") key: Int)
    val String.unmarked get() = length + key
    context(@OrderMark("base-key") key: Int)
    fun String.measure() = length + key

    @get:OrderMark("read") @set:OrderMark("write") @setparam:OrderMark("arg") var binary = 0
    @get:OrderMark("read") @set:OrderMark("write") @setparam:OrderMark("arg") var plain = 0
    @OrderMark("method") fun binary(@OrderMark("parameter") value: Int) = value
    @OrderMark("method") fun plain(@OrderMark("parameter") value: Int) = value

    @OrderMark("base")
    @get:OrderMark("base-read")
    val fixed = 7

    @OrderMark("base")
    @get:OrderMark("base-read")
    @set:OrderMark("base-write")
    @setparam:OrderMark("base-value")
    open var label = "start"

    @OrderMark("base")
    open fun submit(@OrderMark("base-value") text: String) = "base:$text"
}

// These two parents swap index availability with OrderContract and OrderBase.
interface SplitContract {
    @OrderMark("split-contract") val fixed: Int
    @OrderMark("split-contract") fun submit(text: String): String
}

open class SplitBase {
    @OrderMark("split-base") val fixed = 8
    @OrderMark("split-base") fun submit(text: String) = text
}
