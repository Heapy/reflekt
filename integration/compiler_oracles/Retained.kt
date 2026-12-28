package boundary

import external.Library
import external.Marker
import kotlin.reflect.full.memberFunctions
import kotlin.reflect.full.memberProperties

open class Joined : Library(), Marker
class Derived : Joined()
class Bare : Library()

fun main() {
    val source = Joined().remote
    val direct = Bare::class.memberProperties.map { it.name }.sorted()
    val both = Joined::class.memberProperties.map { it.name }.sorted()
    val indirect = Derived::class.memberProperties.map { it.name }.sorted()
    val getters = Joined::class.memberFunctions.count { it.name == "getRemote" }
    println("replacement.rows|$source|$direct|$both|$indirect|$getters")
}
