package boundary

import kotlin.reflect.KParameter
import kotlin.reflect.KVariance
import kotlin.reflect.KVisibility

class EnumAnchor

fun main() {
    val index = KVisibility.PUBLIC.ordinal
    val first = KVisibility.entries[index].name
    val kinds = KParameter.Kind.values().count { it.name == "VALUE" }
    val variance = KVariance.valueOf("OUT")
    val equal = variance.compareTo(KVariance.OUT)
    val anchor = EnumAnchor::class.isFinal
    println("enum.operations|$first|$kinds|$variance|$equal|$anchor")
}
