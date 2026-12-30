package boundary

import io.heapy.reflekt.portable.catalogOf
import kotlin.reflect.KClass
import kotlin.reflect.KVisibility

annotation class Dispatch
annotation class Collect

@Dispatch object Desk
@Dispatch @Collect data class Parcel(val count: Int = 1)
@Collect class Locker

private var reads = 0
private fun current(): KClass<out Annotation> = if (++reads == 1) Dispatch::class else Collect::class

private fun choose() = catalogOf(Desk::class, Parcel::class, Locker::class, Desk::class)
    .annotatedWith(current()).map { entry ->
        "${entry.type.simpleName}:${entry.isObject}:${entry.isData}:${entry.canCreate}"
    }

private fun reference(): List<String> {
    val tag = current()
    return listOf(Desk::class, Parcel::class, Locker::class).filter { root ->
        root.annotations.any { it.annotationClass == tag }
    }.map { root ->
        val singleton = root.objectInstance != null
        val factory = singleton || root.constructors.count { ctor ->
            ctor.visibility == KVisibility.PUBLIC && ctor.parameters.all { it.isOptional }
        } == 1
        "${root.simpleName}:$singleton:${root.isData}:$factory"
    }
}

fun main(args: Array<String>) {
    fun filter() = if (args.single() == "oracle") reference() else choose()
    val first = filter()
    val second = filter()
    println("choice|$first|$second|$reads")
}
