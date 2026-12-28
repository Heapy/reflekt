package lite.suspendresults

import kotlin.coroutines.*
import kotlin.coroutines.intrinsics.COROUTINE_SUSPENDED
import kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn
import kotlinx.reflect.lite.full.callSuspend
import kotlinx.reflect.lite.jvm.kotlin as asLite

@JvmInline value class Text(val text: String)
@JvmInline value class Code(val value: Int)
private var pending: (() -> Unit)? = null
private var delayed = false
private suspend fun number(): Int {
    if (!delayed) return 7
    return suspendCoroutine { continuation -> pending = { continuation.resume(7) } }
}

class Replies {
    suspend fun reply(): Text = Text("test" + number())
    suspend fun code(): Code = Code(number())
    suspend fun unit(): Unit = suspendCoroutineUninterceptedOrReturn { continuation ->
        if (!delayed) return@suspendCoroutineUninterceptedOrReturn null
        pending = { continuation.resumeWith(Result.success(java.util.ArrayDeque<Unit>().poll())) }
        COROUTINE_SUSPENDED
    }
}

fun compareLiteSuspendResults(indexed: Boolean) {
    val type = Replies::class.java.asLite
    val owner = Replies()
    for (name in listOf("reply", "code", "unit")) {
        val fn = type.members.single { it.name == name }
        for (wait in listOf(false, true)) {
            delayed = wait
            var answer: Result<Any?>? = null
            val block: suspend () -> Any? = { fn.callSuspend(owner) }
            block.startCoroutine(Continuation(EmptyCoroutineContext) { check(answer == null); answer = it })
            check((answer == null) == wait && (pending != null) == wait)
            pending?.let { pending = null; it() }
            val result = checkNotNull(answer).getOrThrow()
            val expected: Any? = when (name) {
                "reply" -> if (indexed || wait) Text("test7") else "test7"
                "code" -> Code(7)
                else -> if (indexed || !wait) Unit else null
            }
            check(result == expected) { "$name wait=$wait expected $expected, got $result" }
        }
    }
    println("lite suspend results OK")
}
