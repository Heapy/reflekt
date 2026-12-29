package boundary

import kotlin.reflect.KCallable

fun main(args: Array<String>) {
    val oracle = args.single() == "oracle"
    val property = if (oracle) ::subject else topic
    val mutable = if (oracle) ::batchId else counter
    val extension = if (oracle) String::sendTo else route
    val keys = listOf<KCallable<*>>(::subject, ::batchId, String::sendTo)
    val returned = listOf<KCallable<*>>(property, mutable, extension)
    val matches = keys.zip(returned) { a, b -> a == b && b == a && a.hashCode() == b.hashCode() }
    mutable.set(7)
    println("binary.references|$matches|${property.get()}|$batchId|${extension("ok", "next")}")
}
