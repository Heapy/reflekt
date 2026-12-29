package boundary

import external.Required
import io.heapy.reflekt.Reflekt

class Sentinel
class Packet(val id: String) {
    private constructor(id: CharSequence) : this("hidden:$id")
}
class Batch(val id: String) {
    constructor(first: String, second: String) : this("$first-$second")
}
class Draft(val id: String) {
    constructor(id: CharSequence) : this("wide:$id")
}

fun main(args: Array<String>) {
    val oracle = args.single() == "oracle"
    val local: (String) -> Packet = if (oracle) ::Packet else Reflekt.constructor<Packet, (String) -> Packet>()
    val pair: (String, String) -> Batch = if (oracle) ::Batch else Reflekt.constructor<Batch, (String, String) -> Batch>()
    val binary: (String) -> Required = if (oracle) ::Required else Reflekt.constructor<Required, (String) -> Required>()
    val wide: (CharSequence) -> Draft = if (oracle) ::Draft else Reflekt.constructor<Draft, (CharSequence) -> Draft>()
    val select = if (oracle) {
        val choices = Draft::class.java.constructors.count {
            it.getParameterTypes().single().isAssignableFrom(String::class.java)
        }
        if (choices == 2) "ambiguous" else "unexpected"
    } else try {
        Reflekt.constructor<Draft, (String) -> Draft>()("narrow").id
    } catch (failure: IllegalArgumentException) {
        if (failure.message?.startsWith("Expected one public constructor") != true) throw failure
        "ambiguous"
    }
    println("factory.overloads|${local("sent").id}|${pair("a", "b").id}|${binary("lib").key}|${wide("item").id}|$select")
}
