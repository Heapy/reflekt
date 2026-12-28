import kotlin.reflect.KType
import kotlin.reflect.KTypeProjection
import kotlin.reflect.typeOf

private fun pair(): KType = typeOf<Pair<*, *>>()

fun main() {
    val type = pair()
    val other = pair()
    val original = type.arguments.toList()
    val hash = type.hashCode()
    check(original == listOf(KTypeProjection.STAR, KTypeProjection.STAR))
    val exposed = type.arguments as MutableList<KTypeProjection>
    exposed[1] = KTypeProjection.invariant(typeOf<Int>())
    println("changed=${type.arguments != original} hashChanged=${type.hashCode() != hash}")
    println("shared=${type === other} secondChanged=${other.arguments != original}")
}
