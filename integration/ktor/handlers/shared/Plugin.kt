package handlers

import fixture.bridge.Handler
import fixture.bridge.Handler.Result
import java.lang.reflect.InvocationTargetException
import java.util.concurrent.CompletableFuture
import kotlin.coroutines.*
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
class Reply(@SerialName("message") val body: String, val detail: String? = null)

private fun serialize(text: String, generated: Boolean): String {
    val ctor = replyConstructor()
    checkOrigins(generated, ctor)
    val field = ctor.parameters.single { it.name == "body" }
    val reply = ctor.callBy(mapOf(field to text))
    return Json.encodeToString(reply)
}

class Audit {
    private val steps = mutableListOf<String>()
    fun mark(step: String) { steps += step }
    fun defaultCount(): Int { mark("default"); return 2 }
    fun result(status: Int, value: String) = Result(status, value, steps.joinToString(","))
}

class Greeting(private val audit: Audit, val name: String, val count: Int = audit.defaultCount()) {
    init { audit.mark("init") }

    val label: String get() {
        audit.mark("get")
        return "Hi $name"
    }

    fun render(label: String, separator: String = " / "): String {
        audit.mark("render")
        require(count in 1..4) { "count" }
        return List(count) { label }.joinToString(separator)
    }

    suspend fun finish(signal: CompletableFuture<String>, text: String, prefix: String = "["): String {
        audit.mark("pause")
        val ending = suspendCoroutine<String> { continuation -> signal.thenAccept { continuation.resume(it) } }
        audit.mark("resume")
        if (name == "blocked") error("blocked")
        return "$prefix$text]$ending"
    }
}

class Plugin(private val generated: Boolean) : Handler {
    override fun handle(name: String, count: Int?, signal: CompletableFuture<String>): CompletableFuture<Result> {
        val completion = CompletableFuture<Result>()
        suspend { dispatch(name, count, signal) }.startCoroutine(object : Continuation<Result> {
            override val context = EmptyCoroutineContext
            override fun resumeWith(result: kotlin.Result<Result>) {
                check(result.fold(completion::complete, completion::completeExceptionally))
            }
        })
        return completion
    }

    private suspend fun dispatch(name: String, count: Int?, signal: CompletableFuture<String>): Result {
        val audit = Audit()
        val type = mirror(Greeting::class.java)
        val ctor = type.constructors.single()
        val args = ctor.parameters.filterNot { it.name == "count" && count == null }.associateWith {
            when (it.name) {
                "audit" -> audit
                "name" -> name
                "count" -> checkNotNull(count)
                else -> error("Unknown constructor parameter ${it.name}")
            }
        }
        val model = ctor.callBy(args)
        val label = type.members.single { it.name == "label" }.call(model)
        val render = type.members.single { it.name == "render" }
        val finish = type.members.single { it.name == "finish" }
        check(finish.isSuspend && render.parameters.last().isOptional)
        checkOrigins(generated, ctor, render, finish)
        val text = try {
            render.callBy(mapOf(render.parameters[0] to model, render.parameters[1] to label)) as String
        } catch (failure: InvocationTargetException) {
            val cause = failure.cause
            if (cause !is IllegalArgumentException || cause.message != "count") throw failure
            return audit.result(422, "count")
        }
        return try {
            val output = serialize(resumeHandler(finish, model, signal, text), generated)
            audit.mark("serialize")
            audit.result(200, output)
        } catch (failure: IllegalStateException) {
            if (failure.message != "blocked") throw failure
            audit.result(403, "blocked")
        }
    }
}
