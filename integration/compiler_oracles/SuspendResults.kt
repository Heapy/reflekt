package boundary

import kotlin.coroutines.*
import kotlin.coroutines.intrinsics.COROUTINE_SUSPENDED
import kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn
import kotlin.reflect.KFunction
import kotlin.reflect.full.callSuspend
import kotlin.reflect.full.callSuspendBy

@JvmInline value class Ticket(val text: String)
@JvmInline value class Payload(val data: Any)
@JvmInline value class Code(val number: Int)

interface Source<T> {
    suspend fun read(): T
}

open class Parent {
    open suspend fun label(prefix: String = "default"): Ticket = Ticket(prefix)
}

private var pending: (() -> Unit)? = null
private var delayed = false
private var calls = 0

private suspend fun waitForReply() {
    calls++
    if (delayed) suspendCoroutine { continuation -> pending = { continuation.resume(Unit) } }
}

class Replies : Source<Payload>, Parent() {
    suspend fun present(): Ticket? { waitForReply(); return Ticket("7") }
    suspend fun absent(): Ticket? { waitForReply(); return null }
    suspend fun code(): Code { waitForReply(); return Code(7) }
    override suspend fun read(): Payload { waitForReply(); return Payload("bridge") }
    override suspend fun label(prefix: String): Ticket { waitForReply(); return Ticket(prefix) }
    suspend fun nullable(): Unit? { waitForReply(); return null }

    // A platform tail call may resume a non-nullable Unit continuation with JVM null.
    suspend fun finish(): Unit = suspendCoroutineUninterceptedOrReturn { continuation ->
        calls++
        if (delayed) {
            pending = { continuation.resumeWith(Result.success(java.util.ArrayDeque<Unit>().poll())) }
            COROUTINE_SUSPENDED
        } else Unit
    }
}

private fun observe(block: suspend () -> Any?): Any? {
    var answer: Result<Any?>? = null
    block.startCoroutine(Continuation(EmptyCoroutineContext) { check(answer == null); answer = it })
    check((answer == null) == delayed && (pending != null) == delayed)
    pending?.let { resume ->
        pending = null
        resume()
    }
    return checkNotNull(answer).getOrThrow()
}

fun main(args: Array<String>) {
    // Direct Kotlin calls supply the oracle even for F16 and F17.
    val direct = args.single() == "oracle"
    val service = Replies()
    val source: Source<Payload> = service
    val rows = mutableListOf("suspend.results")
    for (wait in listOf(false, true)) for (named in listOf(false, true)) {
        delayed = wait
        calls = 0
        fun result(method: KFunction<*>, vararg supplied: Any?, call: suspend () -> Any?) = observe {
            when {
                direct -> call()
                named -> method.callSuspendBy(mapOf(method.parameters.first() to service))
                else -> method.callSuspend(service, *supplied)
            }
        }
        val values = listOf(
            result(Replies::present) { service.present() },
            result(Replies::absent) { service.absent() },
            result(Replies::code) { service.code() },
            result(Replies::read) { service.read() },
            result(Source<Payload>::read) { source.read() },
            result(Replies::label, "arg") { if (named) service.label() else service.label("arg") },
            result(Replies::finish) { service.finish(); Unit },
            result(Replies::nullable) { service.nullable() },
        )
        val phase = if (wait) "later" else "now"
        val kind = if (named) "map" else "pos"
        rows += "$phase.$kind=$values/$calls"
    }
    println(rows.joinToString("|"))
}
