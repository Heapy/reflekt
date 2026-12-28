package frozen

import kotlin.reflect.*
import shared.*

class ForwardChild : ForwardBounds()
class RecursiveChild : RecursiveBounds()
class NestedChild : NestedBounds<Int>()
class MutualChild : MutualBounds()

private fun KTypeParameter.arrayBound(component: Class<*>, element: KTypeParameter) {
    val type = upperBounds.single().arguments.single().type!!
    check((type.classifier as KClass<*>).java.componentType == component)
    val arg = type.arguments.single().type!!
    if (component.isArray) {
        check((arg.classifier as KClass<*>).java == component)
        val inner = arg.arguments.single()
        check(inner.variance == KVariance.OUT && inner.type!!.isMarkedNullable)
        check(inner.type!!.classifier == element)
    } else check(arg.classifier == element)
}

fun main(args: Array<String>) {
    val upstream = args.single() == "2.5.0-oracle"
    for (owner in listOf(ForwardChild::class, RecursiveChild::class, NestedChild::class, MutualChild::class)) {
        // F19. Pin the Full failure. Indexed lookups on both versions must resolve all bounds.
        if (upstream) {
            val failure = runCatching { owner.members }.exceptionOrNull()
            check(failure is UninitializedPropertyAccessException && failure.message == "lateinit property upperBounds has not been initialized")
            continue
        }
        val method = owner.members.single { it.name == "run" }
        val params = method.typeParameters
        check(method.parameters.last().type.classifier == params.first())
        check(method.returnType.classifier == params.first())
        when (owner) {
            ForwardChild::class -> {
                params.first().arrayBound(Number::class.java, params.last())
                check(params.last().upperBounds.single() == typeOf<Number>())
            }
            RecursiveChild::class -> params.single().arrayBound(Comparable::class.java, params.single())
            NestedChild::class -> {
                params.first().arrayBound(Array<Int>::class.java, params[1])
                check(params[1].upperBounds.single().classifier == params[2])
                check(params[2].upperBounds.single() == typeOf<Int>())
            }
            MutualChild::class -> {
                params.first().arrayBound(Comparable::class.java, params.last())
                params.last().arrayBound(Comparable::class.java, params.first())
            }
        }
    }
}
