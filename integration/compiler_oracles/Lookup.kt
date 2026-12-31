package boundary

import kotlin.reflect.full.createInstance
import kotlin.reflect.full.declaredMemberFunctions

fun main() {
    val entries = Owner::class.declaredMemberFunctions.map { it.name }.sorted()
    val single = Owner::class.members.single { it.name == "visible" }
    val owner = Owner::class.createInstance()
    val factory = Owner::class.members.single { it.name == "Entry" }
    println("binary.private|$entries|${single.name}|${owner.visible()}|${factory.name}:${owner.Entry()}")
}
