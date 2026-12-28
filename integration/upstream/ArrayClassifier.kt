import kotlin.reflect.full.declaredFunctions
import kotlin.reflect.typeOf

open class Parent<T> {
    fun echo(values: Array<T>) = values
}
class Child : Parent<String>()

fun main() {
    val inherited = Child::class.members.single { it.name == "echo" }.parameters.last().type
    val declared = Parent::class.declaredFunctions.single { it.name == "echo" }.parameters.last().type
    val literal = typeOf<Array<String>>()
    fun row(t: kotlin.reflect.KType) = listOf(
        t == literal, t.classifier == literal.classifier, (t.classifier as kotlin.reflect.KClass<*>).java.name,
    )
    println("declared " + row(declared))
    println("inherited " + row(inherited))
    println("literal " + row(literal))
}
