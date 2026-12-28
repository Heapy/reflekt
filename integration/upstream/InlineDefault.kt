import kotlin.reflect.full.createInstance

@JvmInline value class Plain(val n: Int = 9)
class Regular(val n: Int = 9)

fun main() {
    val constructor = Plain::class.constructors.single()
    check(Plain().n == 9 && Regular::class.createInstance().n == 9)
    check(constructor.parameters.single().isOptional && constructor.call(7).n == 7)
    println(runCatching { Plain::class.createInstance().n })
    println(runCatching { constructor.callBy(emptyMap()).n })
}
