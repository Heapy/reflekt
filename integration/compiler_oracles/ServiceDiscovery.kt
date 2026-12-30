package boundary

import kotlin.reflect.KClass
import kotlin.reflect.full.companionObject
import kotlin.reflect.full.createInstance

private val events = mutableListOf<String>()

enum class Base { DEFAULT; init { events += "base" } }
enum class Module { MAIL; init { events += "module" } }
enum class Capability { SEND; init { events += "capability" } }
enum class Factory { LOCAL; init { events += "factory" } }
enum class Channel { PRIVATE; init { events += "channel" } }

annotation class Theme(val base: Base)
annotation class Export(val module: Module = Module.MAIL)
annotation class Grant(val capabilities: Array<Capability> = [Capability.SEND])
annotation class BuiltBy(val factory: Factory)
annotation class Routing(val channel: Channel)

@Theme(Base.DEFAULT) open class Service
@Grant interface Sender { fun send(): String }

interface Relay : Sender
@Export class Mail : Service(), Relay {
    override fun send() = "ok"
}

class Registry {
    @BuiltBy(Factory.LOCAL)
    companion object
}

@Routing(Channel.PRIVATE) class Inbox {
    init { events += "instance" }
}

private fun discover(type: KClass<*>) = type.members.filter { it.name == "send" }.map { it.name }
private fun create(type: KClass<*>) = type.createInstance()::class.simpleName

fun main() {
    val service: Any = Mail()
    val name = service::class.simpleName
    val known = Mail::class.isInstance(service)
    val cold = events.toList()
    val closed = Mail::class.isFinal
    val header = events.toList()
    val functions = discover(service::class)
    val inherited = events.toList()
    val factory = Registry::class.companionObject?.simpleName
    val nested = events.toList()
    val inbox = create(Inbox::class)
    println("service|$name:$known:$cold|$closed:$header|$functions:$inherited|$factory:$nested|$inbox:$events")
}
