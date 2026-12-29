package external

import kotlin.reflect.KClass

@Target(AnnotationTarget.PROPERTY, AnnotationTarget.PROPERTY_GETTER, AnnotationTarget.FUNCTION, AnnotationTarget.VALUE_PARAMETER)
annotation class PayloadKind(val type: KClass<*>)

interface ArchivedContract {
    @PayloadKind(Array<Array<Int>>::class)
    @get:PayloadKind(Array<Long>::class)
    val ids: Int

    @PayloadKind(Array<String>::class)
    @get:PayloadKind(Array<IntArray>::class)
    val names: String

    @PayloadKind(Array<Array<String>>::class)
    fun accept(@PayloadKind(Array<Double>::class) values: Array<Int>): Unit?

    @PayloadKind(Array<Array<Boolean>>::class)
    fun accept(@PayloadKind(Array<Array<Byte>>::class) values: Array<String>)

    @PayloadKind(Array<Char>::class)
    fun accept(@PayloadKind(Array<Array<Short>>::class) values: Array<Unit?>): Int
}
