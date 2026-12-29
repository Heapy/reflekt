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
    try {
        val unexpected = Locked::class.createInstance()
        events += "constructed-${unexpected.slot}"
    } catch (failure: Exception) {
        val denied = if (failure.javaClass.name == "kotlin.reflect.full.IllegalCallableAccessException")
            failure.cause else failure
        if (denied !is IllegalAccessException || denied.cause != null) throw failure
    }
    println("binary.rejections|$required|$partial|$ambiguous|$hidden|$events")
}

private val events = mutableListOf<String>()

private class Locked(val slot: Int = 19.also { events += "default" }) {
    companion object {
        init { events += "initialize" }
    }
}
