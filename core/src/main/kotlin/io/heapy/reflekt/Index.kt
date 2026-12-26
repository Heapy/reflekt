package io.heapy.reflekt

import io.heapy.reflekt.contract.IndexFormat
import io.heapy.reflekt.index.Registry
import io.heapy.reflekt.index.TypeEntry
import kotlin.jvm.internal.ClassBasedDeclarationContainer
import kotlin.jvm.internal.Reflection
import kotlin.reflect.*

/** Contributors are owned by their compiled Kotlin file. The compiler emits direct references. */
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

/** Install generated contributors before the first lookup. Cannot replace a live index. */
fun installReflektIndex(vararg providers: ReflektIndex) {
    Registry.install(providers.toList())
}

public val lookup get() = Registry.context().lookup
public val catalog get() = lookup.all

/** A typed lookup follows the declaring loader even when the caller uses its own context loader. */
public fun indexedEntry(type: KClass<*>): TypeEntry? {
    val source = (type as? ClassBasedDeclarationContainer)?.jClass ?: return lookup.entry(type)
    return Registry.of(source).lookup.entry(type)
}

/** File facades belong to their defining loader even when the thread has a different context loader. */
public fun indexedFacade(type: Class<*>): List<KFunction<*>>? =
    Registry.of(type).lookup.all.facades[Reflection.getOrCreateKotlinPackage(type)]

/** ABI for lowered KClass.cast. The receiver check works with the stdlib's JVM class reference. */
@Suppress("UNCHECKED_CAST")
fun <T : Any> checkedCast(type: KClass<T>, value: Any?): T {
    if (!type.isInstance(value)) throw TypeCastException("Value cannot be cast to ${type.qualifiedName}")
    return value as T
}
