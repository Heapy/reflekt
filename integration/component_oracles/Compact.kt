package contract

annotation class Check(vararg val words: String)
class Plain
class Labeled(val value: Int)
data class Row(val flag: Boolean)
class Generic<T>(val value: T)
class Nested { class Token }
@Check("a", "b", "c") class LabeledClass
open class Ancestor
class Sub : Ancestor()

class Slots {
    fun noArgs(): Long = 1L
    fun one(x: Int): Int = x + 1
    fun many(x: Int, y: Int): Int = x + y
    fun withDefault(x: Int = 1) = x
    fun spread(vararg values: Int): Int = values.size
    suspend fun delayed(name: String): String = name
    inline fun <reified T> token() = T::class
    context(token: String) fun contextual(x: Int): String = token + x
    context(_: String) fun anonymous(x: Int): Int = x
    fun String.extend(z: Int): Int = length + z
    @Check("fun") fun annotated(@Check("parameter") label: String): String = label
    fun parameterOnly(@Check("parameter") value: String): String = value
    fun deep(table: List<Map<String, Set<Int>>>): Map<*, *> = table.first()
    override fun equals(other: Any?) = this === other
    override fun toString() = "slots"
    override fun hashCode() = 9
}

class Features {
    val code: Int = 2
    @Check("property") val labeled = "value"
    val computed by lazy { "value" }
    val ref: Int get() = 4
}
class DecoratedAny {
    override fun equals(@Check("parameter") other: Any?): Boolean = this === other
    override fun hashCode() = 17
}
