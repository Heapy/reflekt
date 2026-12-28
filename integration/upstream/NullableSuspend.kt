import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.resume
import kotlin.coroutines.startCoroutine
import kotlin.coroutines.suspendCoroutine
import kotlin.reflect.KFunction
import kotlin.reflect.full.callSuspend
import kotlin.reflect.full.callSuspendBy

@JvmInline value class Token(val text: String)

private var pending: Continuation<Unit>? = null

suspend fun token(wait: Boolean): Token? {
    if (wait) suspendCoroutine { pending = it }
    return null
}

private fun observe(wait: Boolean, block: suspend () -> Any?) {
    var completed = false
    block.startCoroutine(Continuation(EmptyCoroutineContext) { result ->
        check(!completed)
        println(result.getOrThrow())
        completed = true
    })
    check(completed != wait)
    if (wait) checkNotNull(pending).resume(Unit)
    check(completed)
}

fun main() {
    val function: KFunction<*> = ::token
    for (wait in listOf(false, true)) {
        observe(wait) { token(wait) }
        observe(wait) { function.callSuspend(wait) }
        observe(wait) { function.callSuspendBy(mapOf(function.parameters.single() to wait)) }
    }
}
