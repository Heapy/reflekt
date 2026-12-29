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

    @Box([Array<Array<Long>>::class]) @get:Box([Array<Visible>::class])
    var marker: Int get() = 0; set(value) { check(value == 42) }
    var generic: T? get() = null; set(value) {}
    @Box([Array<Visible>::class]) @get:Box([Array<Array<String>>::class])
    val String.label: Int get() = length
    @Box([Array<Array<Short>>::class]) @get:Box([Array<Byte>::class])
    val Int.label: Int get() = this
}
annotation class Edge(val owner: String)
@Retention(AnnotationRetention.BINARY) annotation class BinaryEdge
@Retention(AnnotationRetention.SOURCE) annotation class SourceEdge
interface Protocol {
    @Box([Array<Int>::class])
    fun inherited(@Box([Array<Int>::class]) value: String): Int
    @Box([Array<Int>::class]) @get:Box([Array<Int>::class])
    @set:Box([Array<Int>::class]) @setparam:Box([Array<Int>::class])
    var status: Int
    @Edge("abstract") fun abstractOnly(@Edge("abstract") value: String)
    @SourceEdge fun concreteOnly(value: String)
    @get:SourceEdge @set:BinaryEdge @setparam:SourceEdge var setterEdge: Int
    @setparam:BinaryEdge var parameterEdge: Int
    @Edge("contract") @get:Edge("contract") val selected: String
    val unmarked: String
    @get:BinaryEdge val binaryRead: String
    @Edge("contract") val contractOnly: String
}
open class Solid {
    @Box([Array<Array<Visible>>::class])
    fun inherited(@Box([Array<Array<Visible>>::class]) value: String): Int = value.length
    @Box([Array<Array<Visible>>::class]) @get:Box([Array<Array<Visible>>::class])
    @set:Box([Array<Array<Visible>>::class]) @setparam:Box([Array<Array<Visible>>::class])
    var status = 0
    @setparam:BinaryEdge var binaryEdge = 0
    @setparam:SourceEdge var sourceEdge = 0
    @set:Edge("setter") var setterOnly = 0
    @setparam:Edge("explicit") var namedEdge = 0
        set(next) { field = next }
    @setparam:Edge("discard") var discard: Int get() = 0; set(_) {}
    fun abstractOnly(value: String) {}
    @Edge("concrete") fun concreteOnly(@Edge("concrete") value: String) {}
    @get:Edge("get") @set:Edge("set") @setparam:Edge("arg") var setterEdge = 0
    @get:Edge("get") @set:Edge("set") @setparam:Edge("arg") var parameterEdge = 0
    @Edge("class") @get:Edge("read") open var selected = "text"
    @Edge("class") @get:Edge("read") open var unmarked = "text"
    @Edge("class") @get:Edge("read") open var binaryRead = "text"
    open var contractOnly = "text"
}
open class Parent : Solid(), Contract<CharSequence> {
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

    // Both are poll(I) on the JVM. Only the return descriptor distinguishes the overloads.
    @JvmName("poll") @Box([Array<Array<String>>::class])
    fun ready(@Box([Array<Char>::class]) id: Int): Unit? = null
    @JvmName("poll") @Box([Array<Int>::class])
    fun done(@Box([Array<Long>::class]) id: Int) {}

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
