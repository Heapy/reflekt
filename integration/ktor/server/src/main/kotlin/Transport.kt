package web

import fixture.bridge.Handler
import fixture.bridge.Server
import frozen.libraryHeader
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.serialization.kotlinx.json.*
import io.ktor.server.application.*
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.plugins.CannotTransformContentToTypeException
import io.ktor.server.plugins.contentnegotiation.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import io.ktor.server.testing.*
import java.util.concurrent.CompletableFuture
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.future.await
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

@Serializable data class Command(val name: String, val count: Int? = null, val ending: String = "!")
@Serializable data class Problem(val error: String)

private fun Application.routes(handler: Handler) {
    install(ContentNegotiation) { json() }
    routing {
        post("/greet") {
            call.response.header("X-Library", libraryHeader())
            val command = try {
                call.receive<Command>()
            } catch (_: BadRequestException) {
                return@post call.respond(HttpStatusCode.BadRequest, Problem("invalid"))
            } catch (_: CannotTransformContentToTypeException) {
                return@post call.respond(HttpStatusCode.UnsupportedMediaType, Problem("media"))
            }
            val signal = CompletableFuture<String>()
            val pending = handler.handle(command.name, command.count, signal)
            val paused = !pending.isDone
            if (paused) check(signal.complete(command.ending))
            val result = pending.await()
            check(paused == (result.status != 422))
            call.response.header("X-Trace", result.trace)
            if (result.status == 200) call.respondText(result.value, ContentType.Application.Json)
            else call.respond(HttpStatusCode.fromValue(result.status), Problem(result.value))
        }
    }
}

class Transport : Server {
    override fun run(handler: Handler) = testApplication {
        val invocations = AtomicInteger()
        application {
            routes { name, count, signal ->
                invocations.incrementAndGet()
                handler.handle(name, count, signal)
            }
        }

        suspend fun probe(id: String, input: String, code: Int, value: String, trace: String? = null,
                          type: ContentType = ContentType.Application.Json) {
            val before = invocations.get()
            val response = client.post("/greet") { contentType(type); setBody(input) }
            val body = response.bodyAsText()
            check(response.status.value == code) { "$id returned ${response.status} $body" }
            check(response.contentType()?.withoutParameters() == ContentType.Application.Json) { "$id returned ${response.contentType()} $body" }
            check(response.headers["X-Library"] == "v1")
            check(response.headers["X-Trace"] == trace) { "$id trace: ${response.headers["X-Trace"]}" }
            check(invocations.get() - before == if (trace == null) 0 else 1) { "$id invocation count" }
            val expected = buildJsonObject { put(if (code == 200) "message" else "error", value) }
            check(Json.parseToJsonElement(body) == expected) { "$id returned $body" }
            println("HTTP\t$id\t$code\t$trace\t$body")
        }

        val resumed = "init,get,render,pause,resume"
        val normal = "$resumed,serialize"
        probe("omitted", """{"name":"Ada"}""", 200, "[Hi Ada / Hi Ada]!", "default,$normal")
        probe("explicit", """{"name":"Zoë","count":1,"ending":"?"}""", 200, "[Hi Zoë]?", normal)
        probe("upper", """{"name":"K","count":4}""", 200, "[Hi K / Hi K / Hi K / Hi K]!", normal)
        probe("null", """{"name":"A\"B","count":null}""", 200, "[Hi A\"B / Hi A\"B]!", "default,$normal")
        probe("before", """{"name":"Ada","count":0}""", 422, "count", "init,get,render")
        probe("over", """{"name":"Ada","count":5}""", 422, "count", "init,get,render")
        probe("after", """{"name":"blocked"}""", 403, "blocked", "default,$resumed")
        probe("missing", """{"count":3}""", 400, "invalid")
        probe("fraction", """{"name":"Ada","count":1.5}""", 400, "invalid")
        probe("unknown", """{"name":"Ada","extra":3}""", 400, "invalid")
        probe("syntax", "{", 400, "invalid")
        probe("media", """{"name":"Ada"}""", 415, "media", type = ContentType.Text.Plain)
        val before = invocations.get()
        check(client.get("/missing").status == HttpStatusCode.NotFound)
        check(invocations.get() == before)
        println("HTTP\tmissing-route\t404")
    }
}
