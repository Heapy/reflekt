package demo

import java.lang.reflect.InvocationTargetException
import kotlin.coroutines.*
import kotlin.reflect.full.callSuspendBy

class ForeignChild : foreign.UnindexedDefaults() {
    var calls = 0
    var pending: Continuation<String>? = null
    override suspend fun narrow(text: String) = text

    override fun wide(text: String, b: Int, c: Int, d: Int): String {
        calls++
        return text + b + c + d
    }

    override suspend fun async(text: String, b: Int, c: Int, d: Int): String =
        if (text == "wait") suspendCoroutine { pending = it } else wide(text, b, c, d)
}

fun inheritedFailures(full: Boolean) {
    val child = ForeignChild()
    val sync = child::wide
    val async = child::async
    // Narrow defaults go straight through Kotlin's JVM stub, even without the parent index or Full.
    check(child::narrow.callBy(emptyMap()) == "inherited")
    check(sync.call("fully supplied", 1, 2, 3) == "fully supplied123")
    val immediate = runCatching { sync.callBy(emptyMap()) }.exceptionOrNull()
    val raw = runCatching { async.callBy(emptyMap()) }.exceptionOrNull()
    val missing: suspend () -> String = { async.callSuspendBy(emptyMap()) }
    var asynchronous: Throwable? = null
    missing.startCoroutine(Continuation(EmptyCoroutineContext) { asynchronous = it.exceptionOrNull() })
    for (failure in listOf(immediate, raw, asynchronous)) {
        if (full) {
            check(failure is InvocationTargetException && failure.cause is IllegalStateException) { "Unexpected $failure" }
        } else {
            check(failure is UnsupportedOperationException && "fallback" in failure.message.orEmpty()) { "Unexpected $failure" }
        }
    }
    check(child.calls == 1)
    if (!full) return
    check(runCatching { sync.callBy(mapOf(sync.parameters.first() to 2)) }.exceptionOrNull() is IllegalArgumentException)
    check(sync.callBy(mapOf(sync.parameters.first() to "ok")) == "ok123")
    check(child.calls == 2)
    val deferred: suspend () -> String = { async.callSuspendBy(mapOf(async.parameters.first() to "wait")) }
    val outcomes = mutableListOf<Result<String>>()
    deferred.startCoroutine(Continuation(EmptyCoroutineContext) { outcomes += it })
    check(outcomes.isEmpty())
    val cause = IllegalStateException("resumed")
    checkNotNull(child.pending).resumeWithException(cause)
    check(outcomes.single().exceptionOrNull() === cause)
}
