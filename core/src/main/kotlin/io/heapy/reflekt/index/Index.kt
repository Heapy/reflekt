package io.heapy.reflekt.index

import io.heapy.reflekt.contract.IndexFormat
import io.heapy.reflekt.invocation.ProtectedEnumMethod
import io.heapy.reflekt.metadata.MetadataBuilder
import io.heapy.reflekt.platform.PlatformFallback
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicReferenceArray
import kotlin.jvm.internal.ClassBasedDeclarationContainer
import kotlin.jvm.internal.Reflection
import kotlin.reflect.*

/** Contributors are owned by their compiled Kotlin file. The compiler emits direct references. */
@ReflektIndexMetadata(IndexFormat.VERSION)
public interface ReflektIndex {
    public fun formatVersion(): Int
    public fun register(sink: IndexSink)
}

internal fun ReflektIndex.validateFormat() {
    val actual = try { formatVersion() } catch (_: AbstractMethodError) { null }
    if (actual != IndexFormat.VERSION) throw IllegalArgumentException(IndexFormat.mismatch(javaClass.name, actual))
}

/** Optional dependencies can be absent at run time. Initialization and ABI failures must still propagate. */
public fun unavailableDeclaration(error: NoClassDefFoundError, declaration: String) {
    if (error.cause !is ClassNotFoundException) throw error
    java.util.logging.Logger.getLogger("io.heapy.reflekt").warning(
        "Reflekt skipped $declaration because ${error.message} is missing from the runtime classpath",
    )
}

public interface IndexSink {
    public fun addType(
        type: KClass<*>, annotations: String, ancestors: String, instance: (() -> Any)?,
        modifiers: Int, constructors: ((MetadataBuilder) -> Unit)?, details: (MetadataBuilder) -> Unit,
    )
    public fun addProperty(property: KProperty<*>, details: (MetadataBuilder) -> Unit)
    public fun addFunction(function: KFunction<*>, annotations: String, signature: KType, details: (MetadataBuilder) -> Unit, typed: Boolean, completeFacade: Boolean)
}

public fun registerInherited(sink: MetadataBuilder, name: String, signature: KType, flags: Int) {
    if (name != "clone" && name != "finalize") return sink.inherited(name, signature, flags)
    val owner = (signature.arguments.first().type!!.classifier as KClass<*>).java
    val fn = ProtectedEnumMethod(owner, name)
    sink.add(fn, signature, flags, emptyList()) { fn.invokeOpened(it[0]!!, fallback) }
}

/** Install generated contributors before the first lookup. Cannot replace a live index. */
public fun installReflektIndex(vararg providers: ReflektIndex) {
    Registry.install(providers.toList())
}

public val lookup: Lookup get() = Registry.context().lookup
public val catalog: Catalog get() = lookup.all
public fun indexedCatalog(anchor: Class<*>): Catalog = Registry.of(anchor).lookup.all

private val local = AtomicReferenceArray<Any?>(128)

private object InstalledClasses : ClassCache<TypeEntry?>() {
    override fun compute(type: Class<*>): TypeEntry? = Registry.of(type).lookup.entry(type.kotlin)
}

/** A typed lookup follows the declaring loader even when the caller uses its own context loader. */
public fun indexedEntry(type: KClass<*>): TypeEntry? {
    val source = (type as? ClassBasedDeclarationContainer)?.jClass ?: return lookup.entry(type)
    // Foreign misses keep the class cache's retry policy. Even local hidden classes can unload.
    val loader = source.classLoader
    // Bootstrap declarations belong to the primary registry. Reuse its lookup and the caller's mirror.
    if (loader == null) return Registry.of(source).lookup.entry(type)
    if (loader !== ReflektIndex::class.java.classLoader) return InstalledClasses.get(source)
    val slot = source.hashCode() and (local.length() - 1)
    val hit = local[slot]
    if (hit is TypeEntry) return if (hit.type.java === source) hit else InstalledClasses.get(source)
    val missing = (hit as? WeakReference<*>)?.get()
    if (missing === source) return null
    val entry = InstalledClasses.get(source)
    // Hidden classes and their arrays have a slash in the binary name.
    if ((entry != null || missing == null) && '/' !in source.name)
        local.compareAndSet(slot, hit, entry ?: WeakReference(source))
    return entry
}

public fun annotationDefaults(type: KClass<*>): ((String) -> Any)? = indexedEntry(type)?.details?.annotationDefaults

/** File facades belong to their defining loader even when the thread has a different context loader. */
public fun indexedFacade(type: Class<*>): List<KFunction<*>>? =
    Registry.of(type).lookup.all.facades[Reflection.getOrCreateKotlinPackage(type)]

public fun fallback(type: KClassifier): PlatformFallback {
    if (type !is ClassBasedDeclarationContainer) return fallback
    return Registry.of(type.jClass).fallback ?: fallback
}

public val fallback: PlatformFallback
    get() = Registry.context().fallback ?: throw UnsupportedOperationException(
        "No Reflekt metadata for this operation. Index the declaration or enable reflekt { fallback.set(true) }.",
    )
