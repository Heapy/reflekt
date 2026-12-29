package boundary

import external.*
import kotlin.reflect.full.createInstance

private inline fun construct(factory: () -> String) = try {
    factory()
} catch (_: IllegalArgumentException) {
    "rejected"
}

fun main() {
    val required = construct { Required::class.createInstance().key }
    val partial = construct { Partial::class.createInstance().key }
    val ambiguous = construct { Ambiguous::class.createInstance().key }
    val hidden = construct { Fork::class.createInstance().key }
    println("binary.rejections|$required|$partial|$ambiguous|$hidden")
}
