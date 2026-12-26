package io.heapy.reflekt

import io.heapy.reflekt.contract.IndexFormat
import io.heapy.reflekt.index.Lookup
import java.util.ServiceLoader
import kotlin.reflect.*
import kotlin.reflect.full.*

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

internal fun KType.matchesSignature(expected: KType): Boolean {
    if (this == expected) return true
    val actual = arguments
    val wanted = expected.arguments
    if (wanted.size != actual.size || wanted.isEmpty()) return false
    return actual.indices.all { i ->
        val from = actual[i].type ?: return false
        val to = wanted[i].type ?: return false
        if (i == actual.lastIndex) from.fits(to) else to.fits(from)
    }
}

private fun KType.fits(expected: KType): Boolean {
    if (this == expected) return true
    if (isMarkedNullable && !expected.isMarkedNullable) return false
    val source = classifier as? KClass<*> ?: return false
    val target = expected.classifier as? KClass<*> ?: return false
    if (!target.javaObjectType.isAssignableFrom(source.javaObjectType)) return false
    return expected.arguments.isEmpty() || indexedIsSubtypeOf(this, expected)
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

internal fun List<String>.matches(requested: Collection<KClass<out Annotation>>) =
    requested.isEmpty() || requested.any { it.qualifiedName in this }

internal fun KFunction<*>.matches(signature: KType): Boolean {
    val arguments = signature.arguments
    if (parameters.size + 1 != arguments.size) return false
    val expected = arguments.last().type ?: return false
    return returnType.isSubtypeOf(expected) && parameters.indices.all { i ->
        arguments[i].type?.isSubtypeOf(parameters[i].type) == true
    }
}

/** ABI for lowered KClass.cast. The receiver check works with the stdlib's JVM class reference. */
@Suppress("UNCHECKED_CAST")
fun <T : Any> checkedCast(type: KClass<T>, value: Any?): T {
    if (!type.isInstance(value)) throw TypeCastException("Value cannot be cast to ${type.qualifiedName}")
    return value as T
}
