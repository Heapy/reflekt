import kotlin.reflect.KClass

open class Forward {
    fun <T : Comparable<Array<U>>, U : Number> run(value: T) = value
}
open class Recursive {
    fun <T : Comparable<Array<T>>> run(value: T) = value
}
class Child : Forward()
class Peer : Recursive()

fun main() {
    for (owner in listOf(Child::class, Peer::class)) {
        val result = runCatching {
            val method = owner.members.single { it.name == "run" }
            val bound = method.typeParameters.first().upperBounds.single()
            val array = bound.arguments.single().type!!
            check(array.arguments.single().type!!.classifier == method.typeParameters.last())
            (array.classifier as KClass<*>).java.componentType.name
        }
        println("${owner.simpleName} $result")
    }
}
