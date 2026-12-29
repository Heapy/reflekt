package boundary

import io.heapy.reflekt.Reflekt
import io.heapy.reflekt.resolution.indexedCallable
import kotlin.reflect.*
import kotlin.reflect.full.declaredMembers

private fun KType.render(): String {
    val name = when (val type = classifier) {
        is KClass<*> -> type.simpleName
        is KTypeParameter -> type.name
        else -> "?"
    }
    val parts = if (arguments.isEmpty()) "" else arguments.joinToString(",", "<", ">") { part ->
        val prefix = when (part.variance) {
            KVariance.IN -> "in "
            KVariance.OUT -> "out "
            else -> ""
        }
        prefix + (part.type?.render() ?: "*")
    }
    return "$name$parts" + if (isMarkedNullable) "?" else ""
}

private fun KTypeParameter.bounds() = "$name:$variance:" + upperBounds.map { it.render() }.sorted()

private fun KCallable<*>.owner() = parameters.filter { it.kind == KParameter.Kind.INSTANCE }
    .flatMap { it.type.arguments }
    .map { (it.type?.classifier as? KTypeParameter)?.bounds() }

private fun KCallable<*>.signature(): String {
    val values = parameters.filter { it.kind == KParameter.Kind.VALUE }.map { it.type.render() }
    return name + typeParameters.map { it.bounds() } + "$values->" + returnType.render()
}

fun main(args: Array<String>) {
    val type = Decoder::class
    val entries = if (args.single() == "oracle") type.declaredMembers else {
        val functions = Reflekt.methods().declaredIn(type).toList()
        val properties = Reflekt.properties().declaredIn(type).toList()
        (functions + properties).map { indexedCallable(it) }
    }
    val owners = entries.map { it.owner().toString() }.distinct().sorted()
    println("decoder.registry|$owners|" + entries.map { it.signature() }.sorted())
}
