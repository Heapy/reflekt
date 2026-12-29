package boundary

import io.heapy.reflekt.index.IndexSink
import io.heapy.reflekt.index.ReflektIndex
import io.heapy.reflekt.metadata.MetadataBuilder
import java.util.ServiceLoader
import kotlin.reflect.*

// A separately compiled consumer dispatches the public declarations supplied by providers.
private class Settings : IndexSink {
    val properties = mutableListOf<KProperty<*>>()

    override fun addProperty(property: KProperty<*>, details: (MetadataBuilder) -> Unit) {
        properties += property
    }

    override fun addFunction(
        function: KFunction<*>, annotations: String, signature: KType, details: (MetadataBuilder) -> Unit,
        typed: Boolean, completeFacade: Boolean,
    ) = Unit

    override fun addType(
        type: KClass<*>, annotations: String, ancestors: String, instance: (() -> Any)?,
        modifiers: Int, constructors: ((MetadataBuilder) -> Unit)?, details: (MetadataBuilder) -> Unit,
    ) = Unit
}

@Suppress("UNCHECKED_CAST")
fun main(args: Array<String>) {
    val settings = Settings()
    if (args.single() == "oracle") {
        settings.properties += listOf(::title, ::priority, ::publish, String::label)
    } else {
        ServiceLoader.load(ReflektIndex::class.java).forEach { it.register(settings) }
    }
    val values = settings.properties.associateBy { it.name }
    val names = settings.properties.map { it.name }.sorted()
    val writable = values["priority"] as? KMutableProperty0<Int>
    val initial = writable?.get()
    writable?.set(8)
    val caption = (values["title"] as? KProperty0<*>)?.get()
    val tag = (values["label"] as? KProperty1<String, *>)?.get("new")
    val action = (values["publish"] as? KProperty0<*>)?.get() as? Function0<*>
    println("settings|$names|$initial:$priority|$caption|$tag|${action?.invoke()}")
}
