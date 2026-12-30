package io.heapy.reflekt.index

import io.heapy.reflekt.contract.IndexFormat
import io.heapy.reflekt.invocation.ProtectedEnumMethod
import io.heapy.reflekt.metadata.MetadataBuilder
import io.heapy.reflekt.metadata.isPlatformClass
import io.heapy.reflekt.model.ClassOperation
import io.heapy.reflekt.platform.PlatformFallback
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicReferenceArray
import kotlin.jvm.internal.ClassBasedDeclarationContainer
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
    val owner = signature.arguments.first().type!!.classifier as KClass<*>
    val fn = ProtectedEnumMethod(owner.java, name)
    sink.add(fn, signature, flags, emptyList()) { fn.invokeOpened(it[0]!!, fallback(owner)) }
}

/** Install generated contributors before the first lookup. Cannot replace a live index. */
public fun installReflektIndex(vararg providers: ReflektIndex) {
    Registry.install(providers.toList())
}

public val lookup: Lookup get() = Registry.context().lookup
public val catalog: Catalog get() = lookup.all

/** A file facade follows the declaring loader even when the thread has a different context loader. */
public fun indexedLookup(type: Class<*>): Lookup = Registry.of(type).lookup

private val local = AtomicReferenceArray<Any?>(128)

// The defining registry already owns positive entries. A JDK WeakReference, unlike
// the entry itself, cannot retain a plugin loader from a bootstrap ClassValue.
private object InstalledClasses : ClassCache<WeakReference<TypeEntry>?>() {
    // A cleared JDK handle retries through Lookup without caching null or retaining a loader.
    private val retry = WeakReference<TypeEntry>(null)

    override fun sharedParent(owner: ClassLoader?): Boolean = owner?.parent == null

    override fun compute(type: Class<*>): WeakReference<TypeEntry>? {
        val lookup = Registry.of(type).lookup
        if (!lookup.fixedNames) return retry
        val entry = lookup.entry(type.kotlin) ?: return null
        return WeakReference(entry)
    }

    fun find(type: Class<*>): TypeEntry? {
        val installed = get(type) ?: return null
        // Without ClassValue, both the scope and the handle can become weakly reachable.
        return installed.get() ?: Registry.of(type).lookup.entry(type.kotlin)
    }
}

/** A typed lookup follows the declaring loader even when the caller uses its own context loader. */
public fun indexedEntry(type: KClass<*>): TypeEntry? {
    val source = (type as? ClassBasedDeclarationContainer)?.jClass ?: return lookup.entry(type)
    // Parent and sibling loaders keep their retry policy. Even local hidden classes can unload.
    if (source.classLoader !== ReflektIndex::class.java.classLoader) return InstalledClasses.find(source)
    val slot = source.hashCode() and (local.length() - 1)
    val hit = local[slot]
    if (hit is TypeEntry) return if (hit.type.java === source) hit else InstalledClasses.find(source)
    val missing = (hit as? WeakReference<*>)?.get()
    if (missing === source) return null
    val entry = InstalledClasses.find(source)
    // Hidden classes and their arrays have a slash. An inline scan avoids loading kotlin.text here.
    if (entry != null || missing == null && Registry.hasFixedNames) {
        // A directory can supply an equal KClass wrapper without a JVM class token.
        if (entry != null && entry.type !is ClassBasedDeclarationContainer) return entry
        for (c in source.name) if (c == '/') return entry
        local.compareAndSet(slot, hit, entry ?: WeakReference(source))
    }
    return entry
}

/** A missing reader selects the compiled fallback. A missing field in an installed reader returns null. */
public fun annotationDefaults(type: KClass<*>): ((String) -> Any?)? {
    val entry = indexedEntry(type) ?: return null
    return entry.details.annotationDefaults ?: if (type.java.isAnnotation) ({ null }) else null
}

// AnnotationType visits the JVM methods before parsing explicit values. Only
// the order comes from reflection. The generated reader owns every value.
public fun orderedAnnotationDefaults(type: KClass<*>, read: (String) -> Any?): (String) -> Any? {
    val values = mutableMapOf<String, Any>()
    for (method in type.java.declaredMethods) {
        val name = method.name
        values[name] = read(name) ?: continue
    }
    return values::get
}

/** Only platform mirrors can select a provider by the declaring JVM class. */
@JvmSynthetic
public fun availableFallback(type: KClassifier): PlatformFallback? {
    if (type is KClass<*> && !type.isPlatformClass()) return Registry.context().fallback
    return if (type is ClassBasedDeclarationContainer) Registry.of(type.jClass).fallback ?: Registry.context().fallback
    else Registry.context().fallback
}

/** An unindexed literal with replaceable ancestors can use its compiled rows only without a fallback. */
public fun unindexedMembers(type: KClass<*>, operation: ClassOperation): Collection<*>? =
    availableFallback(type)?.classValue(type, operation) as Collection<*>?

public fun fallback(type: KClassifier): PlatformFallback = availableFallback(type) ?: missingFallback()

public val fallback: PlatformFallback
    get() = Registry.context().fallback ?: missingFallback()

private fun missingFallback(): PlatformFallback = throw UnsupportedOperationException(
    "No Reflekt metadata for this operation. Index the declaration or enable reflekt { fallback.set(true) }.",
)
