package probe

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.encoding.AbstractEncoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.modules.EmptySerializersModule

@Serializable
class Envelope<T>(val data: T)

@Serializable
class Reply(@SerialName("message") val text: String, val hint: String? = null)

@OptIn(ExperimentalSerializationApi::class)
private class Sink : AbstractEncoder() {
    val items = mutableListOf<String>()
    override val serializersModule = EmptySerializersModule()
    override fun shouldEncodeElementDefault(
        descriptor: kotlinx.serialization.descriptors.SerialDescriptor, index: Int,
    ) = false

    override fun encodeString(value: String) {
        items += value
    }
}

private inline fun invalid(block: () -> Any?) {
    check(runCatching(block).exceptionOrNull() is IllegalArgumentException)
}

const val WRITE = "write\$Self"

fun main() {
    checkPlain()
    val type = mirror(Reply::class.java)
    val constructors = type.constructors
    val ctor = checkNotNull(primary(type))
    check(ctor.parameters.map { it.name to it.isOptional } == listOf("text" to false, "hint" to true))
    val value = ctor.callBy(mapOf(ctor.parameters.first() to "ok"))
    check(Json.encodeToString(value) == """{"message":"ok"}""")
    check(constructors.size == 2) { constructors.map { it.parameters.map { p -> p.name } } }
    val bridge = constructors.single { it.parameters.size == 4 }
    check(bridge.call(1, "wire", null, null).text == "wire")
    val names = type.members.map { it.name }.sorted()
    check(WRITE in names) { names }
    val fn = type.members.single { it.name == WRITE }
    check(fn.visibility.toString() == "INTERNAL")
    check(fn.parameters.map { it.name } == listOf(null, "self", "output", "serialDesc"))
    check(fn.parameters.map { it.kind.name } == listOf("INSTANCE", "VALUE", "VALUE", "VALUE"))
    val sink = Sink()
    val descriptor = Reply.serializer().descriptor
    val receiver = Reply("receiver")
    check(fn.call(receiver, value, sink, descriptor) == Unit)
    val args = fn.parameters.zip(listOf(receiver, Reply("map"), sink, descriptor)).toMap()
    check(fn.callBy(args) == Unit)
    invalid { fn.call(null, value, sink, descriptor) }
    invalid { fn.call("wrong", value, sink, descriptor) }
    invalid { fn.call(value, sink, descriptor) }
    invalid { fn.callBy(args + (fn.parameters.first() to null)) }
    check(sink.items == listOf("ok", "map")) { sink.items }
    checkViews()
    checkGeneric()
    println("Reply $names ${ctor.parameters.map { it.name }} ${sink.items}")
}

private fun checkGeneric() {
    val generic = mirror(Envelope::class.java)
    val genericFn = generic.members.single { it.name == WRITE }
    check(genericFn.parameters.map { it.name } == listOf(null, "self", "output", "serialDesc", "typeSerial0"))
    val genericSink = Sink()
    val serializer = String.serializer()
    genericFn.call(Envelope("ignored"), Envelope("value"), genericSink, Envelope.serializer(serializer).descriptor, serializer)
    check(genericSink.items == listOf("value")) { genericSink.items }
}
