package cases.suspendunit

import java.util.concurrent.CancellationException
import kotlin.coroutines.*
import kotlin.coroutines.intrinsics.COROUTINE_SUSPENDED
import kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn
import kotlin.reflect.KFunction
import kotlin.reflect.full.callSuspend
import kotlin.reflect.full.callSuspendBy

private var pending: ((Throwable?) -> Unit)? = null

class Tail {
    // At a JVM tail call the continuation can receive a platform null instead of Unit.
    suspend fun unit(): Unit = suspendCoroutineUninterceptedOrReturn { continuation ->
        pending = { error ->
            if (error == null) continuation.resumeWith(Result.success(java.util.ArrayDeque<Unit>().poll()))
            else continuation.resumeWithException(error)
        }
        COROUTINE_SUSPENDED
    }

    suspend fun nullable(): Unit? = suspendCoroutine { continuation ->
        pending = { error ->
            if (error == null) continuation.resume(null)
            else continuation.resumeWithException(error)
        }
    }
}

private fun verify(label: String, expected: Any?, call: suspend () -> Any?) {
    for (error in listOf(null, CancellationException("resume"))) {
        var answer: Result<Any?>? = null
        call.startCoroutine(Continuation(EmptyCoroutineContext) { check(answer == null); answer = it })
        check(answer == null)
        checkNotNull(pending).also { pending = null }(error)
        val outcome = checkNotNull(answer)
        check(outcome.exceptionOrNull() === error)
        if (error == null) check(outcome.getOrThrow() === expected)
        println("case suspend-unit $label $outcome")
    }
}

fun compareSuspendUnit() {
    val owner = Tail()
    val functions: List<KFunction<*>> = listOf(Tail::unit, Tail::nullable)
    for (fn in functions) {
        val expected = if (fn.name == "unit") Unit else null
        verify("${fn.name}.pos", expected) { fn.callSuspend(owner) }
        verify("${fn.name}.map", expected) { fn.callSuspendBy(mapOf(fn.parameters.single() to owner)) }
        verify("${fn.name}.raw", null) {
            suspendCoroutineUninterceptedOrReturn { completion -> fn.call(owner, completion) }
        }
    }
    verify("bound", Unit) { owner::unit.callSuspendBy(emptyMap()) }
}
