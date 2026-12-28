package harness

import kotlin.coroutines.*

private val events = mutableListOf<String>()
private val counts = linkedMapOf<String, Int>()
private var pending: (() -> Unit)? = null

fun <T> step(tag: String, value: T): T {
    events.add(tag)
    counts[tag] = (counts[tag] ?: 0) + 1
    return value
}

fun reject(tag: String): Nothing {
    step(tag, Unit)
    throw IllegalStateException(tag, IllegalArgumentException("cause"))
}

// The continuation runs only after the reflective call has returned COROUTINE_SUSPENDED.
suspend fun pause() = suspendCoroutine<Unit> { continuation ->
    check(pending == null)
    pending = { continuation.resume(step("resume", Unit)) }
}

private fun encode(value: Any?): String = when (value) {
    null -> "null"
    is Boolean, is Int -> value.toString()
    is String -> "s" + value.length + ":" + value
    is List<*> -> value.joinToString(",", "[", "]") { encode(it) }
    else -> error("Unencoded observation of " + value.javaClass.name)
}

fun observe(id: String, operation: String, action: suspend () -> Any?) {
    events.clear()
    counts.clear()
    var outcome: Result<Any?>? = null
    action.startCoroutine(object : Continuation<Any?> {
        override val context = EmptyCoroutineContext
        override fun resumeWith(result: Result<Any?>) {
            check(outcome == null) { "Repeated completion of $id.$operation" }
            outcome = result
        }
    })
    while (true) {
        val resume = pending ?: break
        pending = null
        resume()
    }
    val result = checkNotNull(outcome) { "Lost completion of $id.$operation" }
    val causes = generateSequence(result.exceptionOrNull()) { it.cause }.map { it.javaClass.name }.joinToString(">")
    val calls = counts.entries.joinToString(",") { it.key + "=" + it.value }
    val value = if (result.isSuccess) encode(result.getOrNull()) else "-"
    println(listOf("observe", id, operation, value, causes, calls, events.joinToString(",")).joinToString("\t"))
}
