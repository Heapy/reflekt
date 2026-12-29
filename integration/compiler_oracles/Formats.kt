package boundary

import kotlin.reflect.KClass

class Sentinel
class Packet
annotation class Codec(val carrier: KClass<*>)
annotation class Message(val payload: KClass<*>, val codecs: Array<Codec>)

@Message(Array<Packet>::class, [Codec(Array<Array<Packet>>::class)])
class Envelope

@Message(String::class, [Codec(IntArray::class), Codec(Array<String>::class)])
class Batch
