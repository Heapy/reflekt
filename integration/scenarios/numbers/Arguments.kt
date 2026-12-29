package numbers

// The declared Kotlin type and the JVM slot can have different nullability.
class NumberBox<T : Int?>(val value: T)
open class ExactBase<T : Int> { fun id(x: T): T = x }
class ExactChild : ExactBase<Int>()
open class BoxedBase<T : Int?> {
    var defaults = 0
    fun id(x: T): T = x
    fun required(x: T & Any) = x
    fun defaulted(prefix: Int = ++defaults, x: T) = prefix to x
}
class BoxedChild : BoxedBase<Int?>()
class NarrowChild : BoxedBase<Int>()
class NestedNumber<T : Int?, S : T>(val value: S)
class OptionalNumber<T : Int>(val value: T?)
class RequiredNumber<T : Int?>(val value: T & Any)
class NestedOptional<T : Int, S : T?>(val value: S)
class NestedRequired<T : Int?, S : T>(val value: S & Any)
open class ExactWide<T : Int> {
    fun id(a: Int, b: Int, x: T): T = x
}
class ExactWideChild : ExactWide<Int>()
open class BoxedWide<T : Int?> {
    fun id(a: Int, b: Int, x: T): T = x
}
class NarrowWide : BoxedWide<Int>()
class NumberCheck {
    fun <T : Int?> checked(x: T): T = requireNotNull(x) { "target" }
}

fun <F> compareNumberBounds(
    prefix: String,
    constructor: (Class<*>) -> F,
    method: (Class<*>, String) -> F,
    invoke: (F, Boolean, Array<out Any?>) -> Any?,
) {
    val exact = ExactChild()
    val boxed = BoxedChild()
    val check = NumberCheck()
    fun probe(name: String, fn: F, receiver: Any?, wide: Boolean = false) {
        for (v in listOf<Any?>(null, 1.toShort(), 1, 1L)) {
            val args = when {
                receiver == null -> arrayOf(v)
                wide -> arrayOf(receiver, 1, 2, v)
                else -> arrayOf(receiver, v)
            }
            for (named in listOf(false, true)) {
                val result = runCatching {
                    val value = invoke(fn, named, args)
                    when (value) {
                        is NumberBox<*> -> value.value
                        is NestedNumber<*, *> -> value.value
                        is OptionalNumber<*> -> value.value
                        is RequiredNumber<*> -> value.value
                        is NestedOptional<*, *> -> value.value
                        is NestedRequired<*, *> -> value.value
                        else -> value
                    }
                }.fold({ "success=$it" }, { it.javaClass.simpleName + "/" + it.cause?.javaClass?.simpleName })
                println("$prefix number-bound $name $named ${v?.javaClass?.simpleName} $result")
            }
        }
    }
    probe("box", constructor(NumberBox::class.java), null)
    probe("nested", constructor(NestedNumber::class.java), null)
    probe("optional", constructor(OptionalNumber::class.java), null)
    probe("required", constructor(RequiredNumber::class.java), null)
    probe("lift", constructor(NestedOptional::class.java), null)
    probe("rebound", constructor(NestedRequired::class.java), null)
    probe("method", method(NumberCheck::class.java, "checked"), check)
    probe("exact", method(ExactBase::class.java, "id"), exact)
    probe("specialized", method(ExactChild::class.java, "id"), exact)
    probe("boxed", method(BoxedBase::class.java, "id"), boxed)
    probe("wide", method(ExactWideChild::class.java, "id"), ExactWideChild(), wide = true)
    probe("boxwide", method(BoxedWide::class.java, "id"), BoxedWide<Int?>(), wide = true)
    probe("inherited", method(BoxedChild::class.java, "id"), boxed)
    probe("narrow", method(NarrowChild::class.java, "id"), NarrowChild())
    probe("narrow-required", method(NarrowChild::class.java, "required"), NarrowChild())
    probe("narrow-wide", method(NarrowWide::class.java, "id"), NarrowWide(), wide = true)
}
