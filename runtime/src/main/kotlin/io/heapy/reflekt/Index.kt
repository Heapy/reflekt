package io.heapy.reflekt

import io.heapy.reflekt.contract.IndexFormat
import io.heapy.reflekt.index.Lookup
import java.util.ServiceLoader
import kotlin.reflect.*

/** One contributor per compiled Kotlin file. The compiler emits direct references. */
@ReflektIndexMetadata(IndexFormat.VERSION)
interface ReflektIndex {
    fun formatVersion(): Int
    fun register(sink: IndexSink)
}

internal fun ReflektIndex.validateFormat() {
    val actual = try { formatVersion() } catch (_: AbstractMethodError) { null }
    require(actual == IndexFormat.VERSION) { IndexFormat.mismatch(javaClass.name, actual) }
}

/** Optional dependencies can be absent at run time. Initialization and ABI failures must still propagate. */
fun unavailableDeclaration(error: NoClassDefFoundError, declaration: String) {
    if (error.cause !is ClassNotFoundException) throw error
    java.util.logging.Logger.getLogger("io.heapy.reflekt").warning(
        "Reflekt skipped $declaration because ${error.message} is missing from the runtime classpath",
    )
}

interface IndexSink {
    fun addType(
        type: KClass<*>, annotations: String, ancestors: String, instance: (() -> Any)?,
        modifiers: Int, constructors: ((MetadataBuilder) -> Unit)?, details: (MetadataBuilder) -> Unit,
    )
    fun addProperty(property: KProperty<*>, details: (MetadataBuilder) -> Unit)
    fun addFunction(function: KFunction<*>, annotations: String, signature: KType, details: (MetadataBuilder) -> Unit, typed: Boolean, completeFacade: Boolean)
}

private object Registry {
    var providers: List<ReflektIndex>? = null
    val current = lazy(this) {
        Lookup(providers ?: ServiceLoader.load(ReflektIndex::class.java, ReflektIndex::class.java.classLoader).toList())
    }
}

/** Install generated contributors before the first lookup. Cannot replace a live index. */
fun installReflektIndex(vararg providers: ReflektIndex) {
    synchronized(Registry) {
        check(!Registry.current.isInitialized() && Registry.providers == null) { "Reflekt already initialized" }
        Registry.providers = providers.toList()
    }
}

internal val lookup get() = Registry.current.value
internal val catalog get() = lookup.all

/** ABI for lowered KClass.cast. The receiver check works with the stdlib's JVM class reference. */
@Suppress("UNCHECKED_CAST")
fun <T : Any> checkedCast(type: KClass<T>, value: Any?): T {
    if (!type.isInstance(value)) throw TypeCastException("Value cannot be cast to ${type.qualifiedName}")
    return value as T
}
