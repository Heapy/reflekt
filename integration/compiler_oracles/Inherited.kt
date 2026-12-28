package boundary

import external.Library
import external.Marker
import kotlin.reflect.full.memberProperties

class Joined : Library(), Marker

fun main() {
    val names = Joined::class.memberProperties.map { it.name }.sorted()
    println("binary.inherited|$names")
}
