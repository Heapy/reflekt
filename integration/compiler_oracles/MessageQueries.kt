package reader

import boundary.Batch
import boundary.Codec
import boundary.Envelope
import boundary.Message
import boundary.Packet

// Read identical class literals from source and a previously compiled owner.
@Message(Array<Packet>::class, [Codec(Array<Array<Packet>>::class)])
class Fresh

private fun List<Annotation>.formats() = filterIsInstance<Message>().map { message ->
    message.payload.java.typeName to message.codecs.map { it.carrier.java.typeName }
}

fun main() {
    val first = Envelope::class.annotations.formats()
    val second = Batch::class.annotations.formats()
    val control = Fresh::class.annotations.formats()
    println("message.formats|$first|$second|${first == control}")
}
