package literals
import kotlin.reflect.KClass
class Visible { companion object { init { error("class literal initialized") } } }
@Repeatable annotation class Mark(val target: KClass<*>)
annotation class Box(val nested: Array<KClass<*>>)
annotation class Ref(val kind: KClass<*>, val values: Array<KClass<*>>, val other: Box)
@JvmInline value class Key(val value: Int)
interface Contract<T> {
    @Box([Array<Array<Long>>::class])
    fun convert(value: T): Int = 0
}
open class Parent : Contract<CharSequence> {
    @Box([Array<Array<String>>::class])
    fun tagged(value: Int) = value
    @Box([Array<Array<Boolean>>::class])
    fun tagged(value: Int?) = value
    @Box([Array<Array<IntArray>>::class])
    fun tagged(value: List<Int>) = value.size
    @Box([Array<Array<Byte>>::class])
    @get:JvmName("nameOfReceiver")
    @get:Box([Array<Short>::class])
    val String.annotated get() = length
    @Ref(other = Box([Array<Array<Visible>>::class]), kind = Array<Visible>::class,
        values = [Array<String>::class, Array<Int>::class, Array<IntArray>::class])
    fun tagged(@Box([Array<Long>::class]) n: Int, @Box([Array<Double>::class]) name: String) = n + name.length
    @Mark(Array<Char>::class) @Mark(Array<Array<String>>::class)
    @Box([Array<Any>::class])
    fun tagged(name: String) = name.length
    @Box([Array<String>::class])
    @get:Box([Array<Array<String>>::class])
    val message get() = "ok"

    @JvmOverloads
    fun bridge(@Box([Array<Short>::class]) first: String = "", @Box([Array<Array<Char>>::class]) last: Int) = last
    @JvmName("map") @Box([Array<Array<String>>::class])
    fun input(@Box([Array<Visible>::class]) values: Array<in String>) = values.size
    @JvmName("map") @Box([Array<Int>::class])
    fun text(@Box([Array<Array<Visible>>::class]) values: Array<String>) = values.size

    // Distinct Kotlin names can share JVM arguments and differ only by their JVM return type.
    @JvmName("map") @Box([Array<Double>::class]) fun join(values: Array<String>) = values.joinToString()
    @JvmName("map") @Box([Array<Char>::class]) fun raw(id: Key) = id.value
    @JvmName("map") @Box([Array<Boolean>::class]) fun boxed(id: Key?) = id?.value

    @Box([Array<Int>::class]) fun route(a: Unit) = 1
    @Box([Array<Long>::class]) fun route(b: Array<*>) = 2
    @Box([Array<Byte>::class]) fun route(c: Array<Array<in String>>) = 3
    @Box([Array<Char>::class]) fun route(d: suspend (Int) -> Unit) = 4
    @Box([Array<Float>::class]) fun route(e: Key) = 5
    @Box([Array<Double>::class]) fun route(f: Key?) = 6
    @Box([Array<Visible>::class]) suspend fun route(g: String) = 7

    @Box([Array<Short>::class]) @get:Box([Array<Array<Boolean>>::class])
    @set:Box([Array<Byte>::class]) @setparam:Box([Array<Array<Char>>::class])
    var Array<in String>.payload: Int get() = size; set(value) {}
    @Box([Array<Array<Short>>::class]) @get:Box([Array<Char>::class])
    @set:Box([Array<Array<Byte>>::class]) @setparam:Box([Array<Visible>::class])
    var Array<String>.payload: Int get() = size; set(value) {}
}
