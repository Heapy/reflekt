package boundary

import kotlin.reflect.KCallable
import kotlin.reflect.full.memberFunctions
import kotlin.reflect.full.memberProperties

private annotation class Local

open class Service {
    @Local fun serve() = 1
    @get:Local val revision = 2
}

interface Marker
interface Helpers {
    private fun helper() = 3
    private val secret get() = 4
}
interface Audited {
    fun audit() = 5
}
interface Named {
    val name get() = "supplied"
}
interface Derived : Marker

class Basic : Service(), Marker
class Internal : Service(), Helpers
class Combined : Service(), Helpers, Marker
class Methods : Service(), Marker, Audited
class Properties : Service(), Named
class Layered : Service(), Derived

private fun names(items: Collection<KCallable<*>>) = items.map { it.name }.sorted()

fun main() {
    val basic = names(Basic::class.memberProperties)
    val hidden = names(Internal::class.memberFunctions)
    val combined = names(Combined::class.memberProperties)
    val functions = names(Methods::class.memberFunctions)
    val properties = names(Properties::class.memberProperties)
    val layered = names(Layered::class.memberFunctions)
    println("service.members|$basic|$hidden|$combined|$functions|$properties|$layered")
}
