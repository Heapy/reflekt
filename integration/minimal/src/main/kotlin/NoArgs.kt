package minimal.blocking

import minimal.Item
import kotlin.reflect.full.primaryConstructor

fun main() {
    check(Item::class.primaryConstructor!!.callBy(emptyMap()).id == 7)
    println("Kotlin main OK")
}
