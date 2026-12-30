package boundary

import kotlin.reflect.full.companionObject
import kotlin.reflect.full.companionObjectInstance

fun main() {
    val location = Pickup::class.simpleName
    val known = Pickup::class.isFinal
    val cold = Log.events.toList()
    val desk = Pickup::class.companionObject
    val found = Log.events.toList()
    val same = Pickup::class.companionObjectInstance === Pickup.Desk
    val twice = Log.events.toList()
    val empty = Cabinet::class.companionObjectInstance
    val missing = Log.events.toList()
    val archive = Pickup.Archive::class.isFinal
    println("pickup|$location:$known:$cold|${desk?.simpleName}:$found|$same:$twice|$empty:$missing|$archive:${Log.events}")
}
