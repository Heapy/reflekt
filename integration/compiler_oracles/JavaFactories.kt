package boundary

import java.util.concurrent.atomic.AtomicInteger
import kotlin.reflect.full.createInstance

class Stamp(val slot: Int = 17)

fun main() {
    val first = java.lang.StringBuilder::class.createInstance().append("start")
    val second = java.lang.StringBuilder::class.createInstance().append("finish")
    val sequence = AtomicInteger::class.createInstance().incrementAndGet()
    val stamp = Stamp::class.createInstance().slot
    val nested = Hidden.Visible::class.createInstance().slot
    val mixed = external.Mixed::class.createInstance().key
    val ambiguous = try {
        external.Fork::class.createInstance().key
    } catch (_: IllegalArgumentException) {
        "rejected"
    }
    println("jvm.factories|$first|$second|${first !== second}|$sequence|$stamp|$nested|$events|$mixed|$ambiguous")
}

private val events = mutableListOf<String>()

private class Hidden {
    companion object {
        init { events += "initialize" }
    }

    class Visible(val slot: Int = 23.also { events += "visible" })
}
