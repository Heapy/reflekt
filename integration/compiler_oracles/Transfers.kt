package external

import kotlin.reflect.KClass

@Target(AnnotationTarget.FUNCTION, AnnotationTarget.VALUE_PARAMETER)
annotation class Formats(val kind: KClass<*>)

interface Transfers {
    @Formats(Array<String>::class)
    fun send(@Formats(Array<Array<Int>>::class) values: Array<Int>)

    @Formats(Array<Long>::class)
    fun send(@Formats(Array<Array<Byte>>::class) values: Array<Long>)
}
