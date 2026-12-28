package external

import kotlin.reflect.KClass

@Target(
    AnnotationTarget.VALUE_PARAMETER, AnnotationTarget.FUNCTION,
    AnnotationTarget.PROPERTY_GETTER, AnnotationTarget.PROPERTY_SETTER,
)
annotation class Role(val name: String, val type: KClass<*>)

interface AnnotatedExtensions {
    context(@Role("owner", Array<Int>::class) owner: Int)
    @Role("read", Array<Array<String>>::class)
    fun String.route(@Role("path", Array<Long>::class) path: String): Int

    context(@Role("id", Array<Short>::class) id: Int)
    @Role("write", Array<Array<IntArray>>::class)
    fun @receiver:Role("text", Array<String>::class) String.route(
        @Role("state", Array<Array<Boolean>>::class) state: Boolean,
    ): Int

    context(@Role("cell", Array<Byte>::class) cell: Int)
    @get:Role("reader", Array<Char>::class)
    val String.empty: Int

    context(@Role("row", Array<Boolean>::class) row: Int)
    @get:Role("get", Array<Double>::class)
    @set:Role("set", Array<Any>::class)
    @setparam:Role("value", Array<Float>::class)
    var @receiver:Role("key", Array<IntArray>::class) String.entry: Int
}
