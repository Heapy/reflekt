package query

import sample.Directory
import sample.events
import kotlin.reflect.full.companionObject

fun main() {
    val desk = Directory::class.companionObject
    println("header|${canary()}|${desk?.simpleName}:$events")
}
