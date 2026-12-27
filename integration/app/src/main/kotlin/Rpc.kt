package examples

import kotlin.coroutines.*
import kotlin.reflect.*
import kotlin.reflect.full.*
import io.heapy.reflekt.*

annotation class RpcMethod(val name: String)

class PendingReply {
    private var waiting: Continuation<String>? = null
    suspend fun receive(): String = suspendCoroutine {
        check(waiting == null)
        waiting = it
    }

    fun deliver(value: Result<String>) {
        val continuation = checkNotNull(waiting)
        waiting = null
        continuation.resumeWith(value)
    }
}

class Account(val transport: PendingReply) {
    val calls = mutableListOf<String>()
    @RpcMethod("greet") suspend fun greet(user: String, suffix: String? = "!"): String {
        calls += user
        return "${transport.receive()} $user${suffix.orEmpty()}"
    }
}

class Rpc(private val target: Account) {
    private val methods = Reflekt.methods().declaredIn(Account::class).withAnnotation<RpcMethod>()
        .suspending().returning<String>().toList().associateBy { it.findAnnotation<RpcMethod>()!!.name }

    suspend fun request(method: String, fields: Map<String, Any?>): String {
        val fn = methods.getValue(method)
        val params = fn.valueParameters.associateBy { it.name }
        val arguments = buildMap<KParameter, Any?> {
            put(fn.instanceParameter!!, target)
            for ((name, value) in fields) put(requireNotNull(params[name]) { "Unknown field $name" }, value)
        }
        return fn.callSuspendBy(arguments) as String
    }
}

// Drive a suspended request through the same endpoint after shrinking and native compilation.
internal fun verifyRpc() {
    val transport = PendingReply()
    val account = Container(mapOf(PendingReply::class to transport)).create<Account>()
    val rpc = Rpc(account)
    fun send(method: String, fields: Map<String, Any?>, response: Result<String>?): Result<String> {
        val completions = mutableListOf<Result<String>>()
        suspend { rpc.request(method, fields) }.startCoroutine(Continuation(EmptyCoroutineContext) { completions.add(it) })
        if (response != null) {
            check(completions.isEmpty())
            transport.deliver(response)
        }
        return completions.single()
    }
    val ada = mapOf("user" to "Ada")
    check(send("unknown", ada, null).exceptionOrNull() is NoSuchElementException)
    check(send("greet", emptyMap(), null).exceptionOrNull() is IllegalArgumentException)
    check(send("greet", mapOf("city" to "Paris"), null).exceptionOrNull()?.message == "Unknown field city")
    check(send("greet", mapOf("user" to 42), null).exceptionOrNull() is IllegalArgumentException)
    check(account.calls.isEmpty())
    check(send("greet", ada, Result.success("Hello")).getOrThrow() == "Hello Ada!")
    check(send("greet", mapOf("user" to "Bo", "suffix" to null), Result.success("Hi")).getOrThrow() == "Hi Bo")
    val error = IllegalStateException("transport")
    check(send("greet", ada, Result.failure(error)).exceptionOrNull() === error)
    check(send("greet", ada + ("suffix" to "?"), Result.success("Again")).getOrThrow() == "Again Ada?")
    check(account.calls == listOf("Ada", "Bo", "Ada", "Ada"))
}

internal fun checkClosedConsumers() {
    var complete = false
    val operation: suspend () -> Unit = {
        verifyApplication()
        verifyRpc()
    }
    operation.startCoroutine(Continuation(EmptyCoroutineContext) { it.getOrThrow(); complete = true })
    check(complete)
    println("Application paths OK")
}
