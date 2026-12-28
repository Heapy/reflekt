import kotlin.reflect.KClass
import kotlin.reflect.full.staticProperties

enum class Shade { LIGHT, DARK }

fun main() {
    fun find(type: KClass<*>) = type.staticProperties.single { it.name == "entries" }
    val property = find(Shade::class)
    val literal = Shade::class.staticProperties.single { it.name == "entries" }
    val reference = Shade::entries
    println(listOf(property, literal, reference).map { it.visibility to it.getter.visibility })
}
