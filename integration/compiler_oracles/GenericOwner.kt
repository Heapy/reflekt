package boundary

import kotlin.reflect.full.declaredMemberExtensionProperties

class Inspector {
    val <T : Any> T.key get() = this
}

fun main(args: Array<String>) {
    val property = Inspector::class.declaredMemberExtensionProperties.single()
    val parameters = property.typeParameters.map { "${it.name}:${it.isReified}" }
    // Full 2.4.21 omits generic getter parameters. The property declaration still exposes its type parameter.
    val source = if (args.single() == "oracle") property else property.getter
    val getter = source.typeParameters.map { "${it.name}:${it.isReified}" }
    val value = property.getter.call(Inspector(), "hello")
    println("generic.owner|$parameters|$getter|$value")
}
