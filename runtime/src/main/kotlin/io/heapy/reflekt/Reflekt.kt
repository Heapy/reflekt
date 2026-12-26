package io.heapy.reflekt

import io.heapy.reflekt.index.TypeEntry
import kotlin.reflect.*
import kotlin.reflect.full.*

@Suppress("UNCHECKED_CAST")
object Reflekt {
    /** All indexed public types, including interfaces, abstract classes, enums and annotations. */
    fun types(): List<KClass<*>> = catalog.types.keys.toList()

    /** Kotlin qualified name, including nested classes separated by dots. Never loads arbitrary classes. */
    fun findClass(qualifiedName: String): KClass<*>? = lookup.find(qualifiedName)

    fun inPackage(packageName: String): List<KClass<*>> = catalog.packages[packageName].orEmpty().toList()

    fun annotatedWith(annotation: KClass<out Annotation>): List<KClass<*>> =
        catalog.annotated[annotation.qualifiedName].orEmpty().toList()

    /** All indexed strict descendants, including interfaces, abstract types and singletons. */
    @Suppress("UNCHECKED_CAST")
    fun <T : Any> subtypesOf(base: KClass<T>): List<KClass<out T>> =
        catalog.subtypes[base].mapNotNull { entry ->
            if (entry.type == base || !indexedIsSubclassOf(entry.type, base)) null else entry.type as KClass<out T>
        }

    fun objects() = Objects
    fun classes() = Classes
    fun functions() = Functions()
    fun topLevelFunctions(): List<KFunction<*>> = catalog.declarations.toList()

    inline fun <reified T : Any> classOf(): KClass<T> = T::class
    inline fun <reified T : Any> constructors() = indexedClassValue(T::class, ClassOperation.CONSTRUCTORS) as Collection<KFunction<T>>
    fun properties() = declarations<KProperty<*>>()
    fun methods() = declarations<KFunction<*>>()

    @JvmName("propertiesOf")
    inline fun <reified T : Any> properties() = indexedClassValue(T::class, ClassOperation.MEMBER_PROPERTIES) as Collection<KProperty1<T, *>>
    @JvmName("methodsOf")
    inline fun <reified T : Any> methods() = indexedClassValue(T::class, ClassOperation.MEMBER_FUNCTIONS) as Collection<KFunction<*>>
    inline fun <reified T : Any> createInstance(): T = indexedClassValue(T::class, ClassOperation.CREATE_INSTANCE) as T

    inline fun <reified T : Any> createInstance(arguments: Map<String, Any?>): T =
        preferredConstructor(T::class).callByName(arguments)

    inline fun <reified T : Any> createInstance(resolve: (KParameter) -> Any?): T {
        val constructor = preferredConstructor(T::class)
        val arguments = buildMap {
            for (parameter in constructor.parameters) {
                val value = resolve(parameter)
                if (value !== UseDefault) put(parameter, value)
            }
        }
        return constructor.callBy(arguments)
    }

    /** Return this from a resolver to omit an optional parameter. Null is an explicit value. */
    data object UseDefault

    inline fun <reified T : Any, reified F : Function<T>> constructor(): F =
        constructorFor(T::class, typeOf<F>()) as F
}

@PublishedApi
@Suppress("UNCHECKED_CAST")
internal fun <T : Any> preferredConstructor(type: KClass<T>): KFunction<T> {
    val constructor = indexedClassValue(type, ClassOperation.PRIMARY_CONSTRUCTOR) as KFunction<T>?
        ?: indexedConstructors(type).singleOrNull()
        ?: throw IllegalArgumentException("No unambiguous constructor for $type")
    return indexedFunction(constructor)
}

/** Bind parameters of a constructor, top-level function or bound reference by Kotlin name. */
fun <T> KFunction<T>.callByName(arguments: Map<String, Any?>): T {
    val fn = indexedFunction(this)
    val byName = fn.parameters.associateBy {
        requireNotNull(it.name) { "Bind the receiver first or use callBy with KParameter keys" }
    }
    return fn.callBy(arguments.mapKeys { (name, _) ->
        requireNotNull(byName[name]) { "Unknown argument '$name' for ${this.name}" }
    })
}

@PublishedApi
internal fun constructorFor(type: KClass<*>, signature: KType): KFunction<*> =
    matchingConstructors(type, lookup.entry(type), signature).singleOrNull()
        ?: throw IllegalArgumentException("Expected one public constructor of $type matching $signature")

fun <C : KAnnotatedElement> Iterable<C>.withAnnotations(vararg annotations: KClass<out Annotation>): List<C> =
    filter { item -> annotations.isEmpty() || indexedAnnotations(item).any { it.annotationClass in annotations } }

/** Indexed facts and the original KClass for APIs that require a platform reflection implementation. */
@Suppress("UNCHECKED_CAST")
open class ReflektClass<T : Any> internal constructor(val kClass: KClass<T>) : KAnnotatedElement {
    internal val entry = catalog.types.getValue(kClass)
    private fun has(flag: Int) = entry.has(flag)

    val isData get() = has(ClassModifiers.DATA)
    val isInner get() = has(ClassModifiers.INNER)
    val isValue get() = has(ClassModifiers.VALUE)
    val isCompanion get() = has(ClassModifiers.COMPANION)
    val isOpen get() = has(ClassModifiers.OPEN)
    val isFinal get() = has(ClassModifiers.FINAL)
    val isSealed get() = has(ClassModifiers.SEALED)
    val isAbstract get() = has(ClassModifiers.ABSTRACT)
    val isFun get() = has(ClassModifiers.FUN)
    val visibility get() = KVisibility.PUBLIC
    val simpleName get() = kClass.simpleName
    val qualifiedName get() = kClass.qualifiedName
    val annotationNames get() = entry.annotations
    override val annotations get() = indexedClassValue(kClass, ClassOperation.ANNOTATIONS) as List<Annotation>
    val superclasses get() = indexedClassValue(kClass, ClassOperation.SUPERCLASSES) as List<KClass<*>>
    val sealedSubclasses get() = indexedClassValue(kClass, ClassOperation.SEALED_SUBCLASSES) as List<KClass<out T>>
    val constructors get() = indexedConstructors(kClass)
    val members get() = indexedClassValue(kClass, ClassOperation.MEMBERS) as Collection<KCallable<*>>
    open val objectInstance: T? get() = null

    override fun equals(other: Any?) = other is ReflektClass<*> && kClass == other.kClass
    override fun hashCode() = kClass.hashCode()
    override fun toString() = kClass.toString()
}

class ReflektObject<T : Any> internal constructor(type: KClass<T>) : ReflektClass<T>(type) {
    @Suppress("UNCHECKED_CAST")
    override val objectInstance: T get() = checkNotNull(entry.instance).invoke() as T
}

object Objects {
    inline fun <reified T : Any> withSuperType() = withAnnotations<T>()
    inline fun <reified T : Any> withAnnotations(vararg annotations: KClass<out Annotation>) =
        ObjectQuery<T>(listOf(T::class), annotations.toList())
    fun withSuperTypes(vararg types: KClass<*>) = ObjectQuery<Any>(types.toList(), emptyList())
}

object Classes {
    inline fun <reified T : Any> withSuperType() = withAnnotations<T>()
    inline fun <reified T : Any> withAnnotations(vararg annotations: KClass<out Annotation>) =
        ClassQuery<T>(listOf(T::class), annotations.toList())
    fun withSuperTypes(vararg types: KClass<*>) = ClassQuery<Any>(types.toList(), emptyList())
}

class ObjectQuery<T : Any> @PublishedApi internal constructor(
    @PublishedApi internal val types: List<KClass<*>>,
    @PublishedApi internal val annotations: List<KClass<out Annotation>>,
    @PublishedApi internal val constraints: List<List<KClass<*>>> = emptyList(),
) {
    inline fun <reified Q : T> withSuperType() =
        ObjectQuery<Q>(listOf(Q::class), annotations, constraints + listOf(types))

    inline fun <reified Q : T> withAnnotations(vararg names: KClass<out Annotation>) =
        ObjectQuery<Q>(listOf(Q::class), annotations + names, constraints + listOf(types))

    fun toList() = matching<T>(types, constraints, annotations, ClassModifiers.OBJECT).map(::ReflektObject)
    fun toSet() = toList().toSet()
}

class ClassQuery<T : Any> @PublishedApi internal constructor(
    @PublishedApi internal val types: List<KClass<*>>,
    @PublishedApi internal val annotations: List<KClass<out Annotation>>,
    @PublishedApi internal val constraints: List<List<KClass<*>>> = emptyList(),
    @PublishedApi internal val selection: (ReflektClass<T>) -> Boolean = { true },
) {
    fun inPackage(name: String) = filter { it.kClass.java.packageName == name }

    fun filter(predicate: (ReflektClass<T>) -> Boolean) =
        ClassQuery<T>(types, annotations, constraints) { selection(it) && predicate(it) }

    fun withAnnotations(vararg names: KClass<out Annotation>) =
        ClassQuery(types, annotations + names, constraints, selection)

    inline fun <reified Q : T> withSuperType() =
        ClassQuery<Q>(listOf(Q::class), annotations, constraints + listOf(types)) { @Suppress("UNCHECKED_CAST") selection(it as ReflektClass<T>) }

    @JvmName("withAnnotationsOf")
    inline fun <reified Q : T> withAnnotations(vararg names: KClass<out Annotation>) =
        ClassQuery<Q>(listOf(Q::class), annotations + names, constraints + listOf(types)) { @Suppress("UNCHECKED_CAST") selection(it as ReflektClass<T>) }

    fun toList() = matching<T>(types, constraints, annotations, ClassModifiers.CONCRETE).map(::ReflektClass).filter(selection)
    fun toSet() = toList().toSet()

    inline fun <reified F : Function<*>> constructors(): List<F> =
        matchingConstructors(toList(), typeOf<F>()).map { it as F }
}

@Suppress("UNCHECKED_CAST")
private fun <T : Any> matching(
    types: List<KClass<*>>,
    constraints: List<List<KClass<*>>>,
    annotations: List<KClass<out Annotation>>,
    kind: Int,
): List<KClass<T>> {
    val candidates = types.flatMap { base ->
        catalog.subtypes[base].filter { indexedIsSubclassOf(it.type, base) }
    }
    return candidates.asSequence().filter { entry ->
        entry.has(kind) && entry.annotations.matches(annotations) &&
            constraints.all { group -> group.isEmpty() || group.any { indexedIsSubclassOf(entry.type, it) } }
    }.map { it.type as KClass<T> }.distinct().toList()
}

@PublishedApi
internal fun matchingConstructors(types: List<ReflektClass<*>>, signature: KType) =
    types.flatMap { matchingConstructors(it.kClass, it.entry, signature) }

private fun matchingConstructors(type: KClass<*>, entry: TypeEntry?, signature: KType): List<KFunction<*>> {
    val details = entry?.constructorDetails
    if (details != null && details.completeness.constructors) {
        return details.functions.values.mapNotNull { fn ->
            if (fn.flags.isConstructor && fn.visibility == KVisibility.PUBLIC && fn.signature.matchesSignature(signature))
                fn.reference as KFunction<*> else null
        }
    }
    return indexedConstructors(type).filter { it.visibility == KVisibility.PUBLIC && it.matches(signature) }
}

class Functions {
    inline fun <reified F : Function<*>> withAnnotations(vararg annotations: KClass<out Annotation>) =
        FunctionQuery<F>(typeOf<F>(), annotations.toList())
}

class FunctionQuery<F : Function<*>> @PublishedApi internal constructor(
    private val signature: KType,
    private val annotations: List<KClass<out Annotation>>,
) {
    @Suppress("UNCHECKED_CAST")
    fun toList(): List<F> = catalog.functions.filter {
        it.annotations.matches(annotations) && it.matches(signature)
    }.map { it.function as F }
    fun toSet(): Set<F> = toList().toSet()
}

object SmartReflekt {
    inline fun <reified T : Any> classes() = Selection { Reflekt.classes().withSuperType<T>().toList() }
    inline fun <reified T : Any> objects() = Selection { Reflekt.objects().withSuperType<T>().toList() }
    inline fun <reified F : Function<*>> functions() = FunctionSelection<F>(typeOf<F>())
}

class Selection<T>(private val values: () -> List<T>) {
    fun filter(predicate: (T) -> Boolean) = Selection { values().filter(predicate) }
    fun resolve(): List<T> = values()
}

class FunctionSelection<F : Function<*>> @PublishedApi internal constructor(
    private val signature: KType,
    private val predicates: List<(KFunction<*>) -> Boolean> = emptyList(),
) {
    fun filter(predicate: (KFunction<*>) -> Boolean) = FunctionSelection<F>(signature, predicates + predicate)

    @Suppress("UNCHECKED_CAST")
    fun resolve(): List<F> = catalog.functions.filter { fn ->
        fn.matches(signature) && predicates.all { it(fn.function) }
    }.map { it.function as F }
}
