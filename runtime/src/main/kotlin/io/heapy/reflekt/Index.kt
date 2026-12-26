package io.heapy.reflekt

import io.heapy.reflekt.contract.IndexFormat
import io.heapy.reflekt.metadata.ClassMetadata
import io.heapy.reflekt.index.Hierarchy
import io.heapy.reflekt.resolution.ConstructorResolver
import io.heapy.reflekt.resolution.MemberResolver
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

internal class Catalog(providers: Iterable<ReflektIndex>) : IndexSink {
    val types = linkedMapOf<KClass<*>, TypeEntry>()
    val names = mutableMapOf<String, KClass<*>>()
    val packages = mutableMapOf<String, MutableList<KClass<*>>>()
    val annotated = mutableMapOf<String, MutableList<KClass<*>>>()
    val subtypes by lazy { Hierarchy(types.values) }
    val functions = mutableListOf<FunctionEntry>()
    val facades = mutableMapOf<KDeclarationContainer, MutableList<KFunction<*>>>()
    val declarations = mutableListOf<KFunction<*>>()
    val topLevel = mutableMapOf<KDeclarationContainer, MutableMap<String, Lazy<ClassMetadata>>>()

    init {
        providers.forEach { it.validateFormat(); it.register(this) }
    }

    override fun addType(
        type: KClass<*>, annotations: String, ancestors: String, instance: (() -> Any)?,
        modifiers: Int, constructors: ((MetadataBuilder) -> Unit)?, details: (MetadataBuilder) -> Unit,
    ) {
        add(TypeEntry(type, annotations.lines().filter(String::isNotEmpty), ancestors.lines(),
            instance, ClassModifiers(modifiers), constructors, details))
    }

    private fun add(entry: TypeEntry) {
        val type = entry.type
        types[type] = entry
        type.qualifiedName?.let { names[it] = type }
        packages.getOrPut(type.java.packageName, ::mutableListOf).add(type)
        for (annotation in entry.annotations.distinct()) annotated.getOrPut(annotation, ::mutableListOf).add(type)
    }

    fun include(file: Catalog) {
        file.types.values.forEach(::add)
        functions += file.functions
        declarations += file.declarations
        for ((key, members) in file.facades) facades.getOrPut(key, ::mutableListOf).addAll(members)
        for ((key, members) in file.topLevel) topLevel.getOrPut(key, ::mutableMapOf).putAll(members)
    }

    override fun addFunction(function: KFunction<*>, annotations: String, signature: KType, details: (MetadataBuilder) -> Unit, typed: Boolean, completeFacade: Boolean) {
        registerTopLevel(function, details)
        if (completeFacade && function is kotlin.jvm.internal.CallableReference) {
            facades.getOrPut(function.owner, ::mutableListOf).add(function)
        }
        declarations += function
        if (typed) functions += FunctionEntry(function, annotations.lines().filter(String::isNotEmpty), signature)
    }

    override fun addProperty(property: KProperty<*>, details: (MetadataBuilder) -> Unit) = registerTopLevel(property, details)

    private fun registerTopLevel(reference: KCallable<*>, details: (MetadataBuilder) -> Unit) {
        if (reference is kotlin.jvm.internal.CallableReference) {
            topLevel.getOrPut(reference.owner, ::mutableMapOf)[reference.signature] = lazy { buildMetadata(details) }
        }
    }
}

internal class TypeEntry(
    val type: KClass<*>,
    val annotations: List<String>,
    val ancestors: List<String>,
    val instance: (() -> Any)?,
    val modifiers: ClassModifiers,
    constructors: ((MetadataBuilder) -> Unit)?,
    initialize: (MetadataBuilder) -> Unit,
) {
    // Generic constructors share their owner's type parameters with the other declarations.
    val members by lazy { MemberResolver(buildMetadata(initialize)) }
    val constructors by lazy { ConstructorResolver(if (constructors == null) details else buildMetadata(constructors)) }
    val constructorDetails get() = constructors.metadata
    val details get() = members.metadata
    fun has(flag: Int) = modifiers.has(flag)
}

internal data class FunctionEntry(val function: KFunction<*>, val annotations: List<String>, val signature: KType) {
    fun matches(expected: KType) = signature.matchesSignature(expected)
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
        Lookup(providers ?: ServiceLoader.load(ReflektIndex::class.java, Reflekt::class.java.classLoader).toList())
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
