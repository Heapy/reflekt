package boundary

import external.Defaulted
import external.Fork
import external.Mixed
import external.Required
import kotlin.reflect.full.createInstance

private inline fun attempt(factory: () -> String): String = try {
    factory()
} catch (_: IllegalArgumentException) {
    "rejected"
}

fun main() {
    val valid = attempt { Defaulted::class.createInstance().key }
    val required = attempt { Required::class.createInstance().key }
    val extra = attempt { Mixed::class.createInstance().key }
    val ambiguous = attempt { Fork::class.createInstance().key }
    println("binary.creation|$valid|$required|$extra|$ambiguous")
}
