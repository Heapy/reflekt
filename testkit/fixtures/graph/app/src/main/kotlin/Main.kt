package app

import io.heapy.reflekt.Reflekt
import sample.Handler

object Local : Handler {
    override fun handle() = "local"
}

private fun version(type: Class<*>) =
    type.getAnnotation(Metadata::class.java).metadataVersion.take(2).joinToString(".")

fun main() {
    println("STDLIB " + KotlinVersion.CURRENT)
    println("VERSIONS " + version(Local::class.java) + "/" + version(Handler::class.java))
    val handlers = Reflekt.objects().withSuperType<Handler>().toList()
    println("HANDLERS " + handlers.map { it.objectInstance.handle() }.sorted().joinToString(","))
    val providers = Handler::class.java.classLoader
        .getResources("META-INF/services/io.heapy.reflekt.index.ReflektIndex").toList()
        .flatMap { it.readText().lineSequence().filter(String::isNotBlank).toList() }.sorted()
    check(providers.size == 2 && providers.distinct() == providers) { providers }
    println("PROVIDERS " + providers.joinToString(","))
}
