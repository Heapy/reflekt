package boundary

import java.util.concurrent.atomic.AtomicInteger
import kotlin.reflect.full.createInstance

class Stamp(val slot: Int = 17)

fun main() {
    val first = java.lang.StringBuilder::class.createInstance().append("start")
    val second = java.lang.StringBuilder::class.createInstance().append("finish")
    val sequence = AtomicInteger::class.createInstance().incrementAndGet()
    val stamp = Stamp::class.createInstance().slot
    println("jvm.factories|$first|$second|${first !== second}|$sequence|$stamp")
}
