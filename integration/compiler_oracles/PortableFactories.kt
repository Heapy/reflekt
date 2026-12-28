package boundary

import io.heapy.reflekt.portable.catalogOf
import kotlin.reflect.KClass
import kotlin.reflect.KVisibility
import kotlin.reflect.full.createInstance

private var calls = 0
private fun service() = "service-${++calls}"

open class Starter(val tag: String = service())
class Plain
class Unique private constructor(val id: Int = 0) {
    constructor(label: String = "row") : this(label.length)
}
class Ambiguous(val key: String = "row") {
    constructor(id: Int = 1) : this(id.toString())
}
class Restricted private constructor()
class Required(val id: Int)
class Variadic(vararg names: String)
class Holder<T>
class Owner { inner class Child }
abstract class Abstract public constructor()

private fun KClass<*>.eligible(): Boolean =
    !isAbstract && !isInner && typeParameters.isEmpty() && constructors.count { ctor ->
        ctor.visibility == KVisibility.PUBLIC && ctor.parameters.all { it.isOptional }
    } == 1

fun main(args: Array<String>) {
    val names: List<String?>
    val start: () -> String?
    if (args.single() == "oracle") {
        val roots = listOf(Starter::class, Plain::class, Unique::class, Ambiguous::class, Restricted::class,
            Required::class, Variadic::class, Holder::class, Owner.Child::class, Abstract::class)
        names = roots.filter { it.eligible() }.map { it.simpleName }
        start = { Starter::class.createInstance().tag }
    } else {
        val catalog = catalogOf(Starter::class, Plain::class, Unique::class, Ambiguous::class, Restricted::class,
            Required::class, Variadic::class, Holder::class, Owner.Child::class, Abstract::class)
        val eligible = catalog.types.filter { it.canCreate }
        names = eligible.map { it.type.simpleName }
        val entry = eligible.singleOrNull { it.type == Starter::class }
        start = { entry?.let { (it.create() as Starter).tag } }
    }
    println("portable.factories|$names|$calls|${start()}|${start()}|$calls")
}
