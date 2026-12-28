import kotlin.reflect.KTypeProjection
import kotlin.reflect.full.createType

@Target(AnnotationTarget.TYPE)
private annotation class Sample

fun main() {
    val arguments = mutableListOf(KTypeProjection.STAR, KTypeProjection.STAR)
    val annotations = mutableListOf(Sample())
    val type = Pair::class.createType(arguments, annotations = annotations)
    check(type.arguments.size == 2 && type.annotations.size == 1)
    arguments.clear()
    annotations.clear()
    println("arguments=${type.arguments.size} annotations=${type.annotations.size}")
}
