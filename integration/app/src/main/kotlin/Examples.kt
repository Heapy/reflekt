package examples

import io.heapy.reflekt.*
import kotlin.reflect.*
import kotlin.reflect.full.*

class Messages(val prefix: String = "Hello")

// Bind known services and leave optional arguments to Kotlin.
class Container(private val services: Map<KClassifier, Any>) {
    inline fun <reified T : Any> create(): T = Reflekt.createInstance<T> { resolve(it) }
    fun resolve(parameter: KParameter): Any = services[parameter.type.classifier]
        ?: if (parameter.isOptional) Reflekt.UseDefault else error("Missing service for ${parameter.name}")
}

annotation class Get(val path: String)
annotation class Subscribe
data class Greeting(val name: String, val punctuation: String = "!")

class Api(val messages: Messages, val guest: String = "guest") {
    val received = mutableListOf<Greeting>()

    @Get("/hello") suspend fun hello(name: String = guest) = "${messages.prefix} $name"
    @Subscribe fun onGreeting(event: Greeting) { received += event }
}

class Router(private val api: Api) {
    private val routes = Reflekt.methods().declaredIn(Api::class).withAnnotation<Get>()
        .suspending().returning<String>().toList().associateBy { it.findAnnotation<Get>()!!.path }

    suspend fun handle(path: String, query: Map<String, String>): String {
        val handler = routes.getValue(path)
        val arguments = buildMap<KParameter, Any?> {
            put(handler.instanceParameter!!, api)
            for (p in handler.valueParameters) if (p.name in query) put(p, query.getValue(p.name!!))
        }
        return handler.callSuspendBy(arguments) as String
    }
}

class EventBus(private val listener: Api) {
    private val subscriptions = Reflekt.methods().declaredIn(Api::class).withAnnotation<Subscribe>()
        .toList().groupBy { it.valueParameters.single().type.classifier }

    fun publish(event: Any) {
        subscriptions[event::class].orEmpty().forEach { it.call(listener, event) }
    }
}

object GreetingCodec {
    fun encode(value: Greeting): Map<String, String> = Reflekt.properties<Greeting>()
        .associate { it.name to (it.get(value) as String) }

    fun decode(fields: Map<String, String>) = Reflekt.createInstance<Greeting>(fields)
}

suspend fun main() {
    val api = Container(mapOf(Messages::class to Messages())).create<Api>()
    val router = Router(api)
    check(router.handle("/hello", emptyMap()) == "Hello guest")
    check(router.handle("/hello", mapOf("name" to "Ada")) == "Hello Ada")
    val event = GreetingCodec.decode(mapOf("name" to "Ada"))
    check(GreetingCodec.encode(event) == mapOf("name" to "Ada", "punctuation" to "!"))
    EventBus(api).apply { publish("ignored"); publish(event) }
    check(api.received == listOf(Greeting("Ada")))
    println("Examples OK")
}
