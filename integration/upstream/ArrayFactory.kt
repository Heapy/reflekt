import kotlin.jvm.internal.Reflection
import kotlin.reflect.*
import kotlin.reflect.full.createType

fun main() {
    val owner = Array<String>::class
    val literal = typeOf<Array<*>>()
    fun inspect(type: KType) = listOf(
        type.classifier == owner, type == literal, literal == type, type.hashCode() == literal.hashCode(),
    )
    println("factory " + inspect(Reflection.typeOf(owner.java, KTypeProjection.STAR)))
    if (System.getProperty("full") == "true") {
        println("create " + inspect(owner.createType(listOf(KTypeProjection.STAR))))
    }
}
