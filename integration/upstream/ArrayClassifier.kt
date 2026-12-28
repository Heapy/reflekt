import kotlin.reflect.*
import kotlin.reflect.full.declaredFunctions

open class Parent<T> {
    fun echo(values: Array<T>) = values
    fun write(values: Array<in T>) = values
    fun <U : T> bounded(values: Array<U>) = values
}
class Child : Parent<String>()
class IntChild : Parent<Int>()

fun main() {
    fun row(t: KType, literal: KType) = listOf(
        t == literal, t.classifier == literal.classifier, (t.classifier as KClass<*>).java.name,
    )
    for ((name, literal) in listOf("echo" to typeOf<Array<String>>(), "write" to typeOf<Array<in String>>())) {
        val inherited = Child::class.members.single { it.name == name }.parameters.last().type
        val declared = Parent::class.declaredFunctions.single { it.name == name }.parameters.last().type
        println("$name declared " + row(declared, literal))
        println("$name inherited " + row(inherited, literal))
        println("$name literal " + row(literal, literal))
    }
    val method = IntChild::class.members.single { it.name == "bounded" }
    val type = method.parameters.last().type
    check(type.arguments.single().type!!.classifier == method.typeParameters.single())
    check(method.typeParameters.single().upperBounds.single() == typeOf<Int>())
    println("bounded " + (type.classifier as KClass<*>).java.name + " " + type.arguments.size)
}
