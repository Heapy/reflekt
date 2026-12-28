package observer

import io.heapy.reflekt.portable.catalogOf
import library.Base
import library.Local
import library.Service
import library.Visible
import kotlin.reflect.KClass

fun observe(): List<KClass<*>> {
    val catalog = catalogOf(Service::class)
    val entry = catalog.types.single()
    val expected = entry.annotations
    check(expected.first() == Visible::class && expected.last() == Local::class)
    check(entry.create() is Service)
    check(catalog.subtypesOf(Base::class).single() === entry)
    check(catalog.annotatedWith(Visible::class).single() === entry)
    val subtype = catalogOf(Service::class).subtypesOf(Base::class).single()
    val annotated = catalogOf(Service::class).annotatedWith(Visible::class).single()
    check(subtype.annotations == expected && annotated.annotations == expected)
    check(catalogOf(Service::class).annotatedWith(Deprecated::class).isEmpty())
    return expected
}

fun main() = println("Portable markers " + observe().map { it.qualifiedName })
