package boundary

import kotlin.reflect.full.companionObject
import kotlin.reflect.full.memberFunctions
import kotlin.reflect.full.memberProperties

fun main() {
    val kind = Shipping::class.simpleName
    val absent = Shipping::class.companionObject
    val cold = "$kind:$absent:${Reads.events}"
    val quotes = Shipping::class.memberFunctions.count { it.name == "quote" }
    val first = "$quotes:${Reads.events}"
    val rates = Branch::class.memberProperties.map { it.name }
    val second = "$rates:${Reads.events}"
    val count = Branch::class.members.count { it.name == "rate" }
    val repeat = Shipping::class.members.count { it.name == "quote" }
    println("prices|$cold|$first|$second|$count:$repeat:${Reads.events}")
}
