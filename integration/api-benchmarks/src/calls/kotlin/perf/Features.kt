package perf

import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.intrinsics.COROUTINE_SUSPENDED
import kotlin.coroutines.intrinsics.startCoroutineUninterceptedOrReturn
import kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn
import kotlin.coroutines.resume

class Gate {
    lateinit var pending: Continuation<Int>
}

class Target {
    fun <T> items(item: T): List<T> = listOf(item)

    suspend fun paused(gate: Gate): Int = suspendCoroutineUninterceptedOrReturn {
        gate.pending = it
        COROUTINE_SUSPENDED
    }
}

internal class Features : Continuation<Int> {
    private val target = Target()
    private val type = mirror(target.javaClass)
    private val method = type.members.single { it.name == "items" }
    private val handler = type.members.single { it.name == "paused" }
    private val gate = Gate()
    private val task: suspend () -> Int = { callHandler(handler, target, gate) }

    override val context = EmptyCoroutineContext
    private var answer = 0

    override fun resumeWith(result: Result<Int>) {
        answer = result.getOrThrow()
    }

    fun generic(): String = (method.returnType.arguments.single().type!!.classifier as Parameter).name

    // Cross a real suspension point and resume synchronously to exclude scheduler noise.
    fun suspended(input: Int): Int {
        check(task.startCoroutineUninterceptedOrReturn(this) === COROUTINE_SUSPENDED)
        gate.pending.resume(input)
        return answer
    }
}
