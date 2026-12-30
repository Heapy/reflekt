package shared

interface ActionSlot<T> {
    var value: T
    fun swap(element: T = value): T
}

interface TextAccess : ActionSlot<String>
abstract class TextBase : ActionSlot<String>
abstract class AbstractStore<T> : ActionSlot<T> {
    abstract override var value: T
    abstract override fun swap(element: T): T
}
open class ActionStore<T>(override var value: T) : ActionSlot<T> {
    override fun swap(element: T): T = value.also { value = element }
}

@Target(AnnotationTarget.FUNCTION, AnnotationTarget.VALUE_PARAMETER)
annotation class SlotMark

abstract class SlotLabel {
    @SlotMark abstract override fun toString(): String
}

interface MarkedSlot {
    @SlotMark override fun equals(@SlotMark other: Any?): Boolean
    @SlotMark override fun hashCode(): Int
    @SlotMark override fun toString(): String
    @SlotMark fun matches(@SlotMark other: Any?): Boolean
}

interface SharedRoute<T> {
    fun route(item: T, zone: String = "shared") = "$zone-$item".also { require(item != 4) }
}

interface Batch<T> {
    fun apply(item: T? = null, start: Int = 1, end: Int = start + 1, next: Int = end + 1): String
}
interface BatchView : Batch<String>
open class BatchWriter<T> : Batch<T> {
    override fun apply(item: T?, start: Int, end: Int, next: Int): String {
        require(start >= 0)
        return "$item:$start:$end:$next"
    }
}

@Target(AnnotationTarget.PROPERTY, AnnotationTarget.PROPERTY_GETTER, AnnotationTarget.PROPERTY_SETTER,
    AnnotationTarget.VALUE_PARAMETER)
annotation class SlotOrigin(val source: String)

interface SlotPort<T> {
    @SlotOrigin("port")
    @get:SlotOrigin("port.read")
    @set:SlotOrigin("port.write")
    @setparam:SlotOrigin("port.value")
    var entry: T
}

// The deployed interface can change its type argument underneath a frozen child.
typealias ContractText = REVISION_TYPE
interface SlotContract : SlotPort<ContractText>

open class SlotStore<T>(value: T) {
    @SlotOrigin("store")
    @get:SlotOrigin("store.read")
    @set:SlotOrigin("store.write")
    @setparam:SlotOrigin("store.value")
    open var entry: T = value
}
