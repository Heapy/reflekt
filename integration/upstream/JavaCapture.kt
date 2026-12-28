import kotlin.reflect.full.isSubtypeOf
import kotlin.reflect.typeOf

private class KotlinList<T> : ArrayList<T>()

private fun view(values: ArrayList<out Number?>): List<Number> = values

fun main() {
    val source: ArrayList<out Number?> = arrayListOf<Number?>(null)
    val exposed: List<Number> = view(source)
    val numbers = typeOf<List<Number>>()
    println(typeOf<ArrayList<out Number?>>().isSubtypeOf(numbers))
    println(typeOf<ArrayList<Number?>>().isSubtypeOf(numbers))
    println(typeOf<MutableList<out Number?>>().isSubtypeOf(numbers))
    println(typeOf<KotlinList<out Number?>>().isSubtypeOf(numbers))
    println(runCatching { exposed[0].toInt() }.exceptionOrNull()?.javaClass?.simpleName)
}
