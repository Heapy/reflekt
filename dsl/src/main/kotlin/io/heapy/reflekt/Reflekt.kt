package io.heapy.reflekt

import io.heapy.reflekt.model.*
import io.heapy.reflekt.index.TypeEntry
import io.heapy.reflekt.index.catalog
import io.heapy.reflekt.index.indexedEntry
import io.heapy.reflekt.index.lookup
import io.heapy.reflekt.resolution.indexedFunction
import io.heapy.reflekt.resolution.matchingConstructors
import io.heapy.reflekt.runtime.*
import kotlin.reflect.*

@Suppress("UNCHECKED_CAST")
public object Reflekt {
    /** All indexed public types, including interfaces, abstract classes, enums and annotations. */
    public fun types(): List<KClass<*>> = catalog.types.keys.toList()

    /** Kotlin qualified name, including nested classes separated by dots. Never loads arbitrary classes. */
    public fun findClass(qualifiedName: String): KClass<*>? = lookup.find(qualifiedName)

    public fun inPackage(packageName: String): List<KClass<*>> = discovery.packages[packageName].orEmpty().toList()

    public fun annotatedWith(annotation: KClass<out Annotation>): List<KClass<*>> =
        discovery.annotated[annotation.qualifiedName].orEmpty().toList()

    /** All indexed strict descendants, including interfaces, abstract types and singletons. */
    @Suppress("UNCHECKED_CAST")
    public fun <T : Any> subtypesOf(base: KClass<T>): List<KClass<out T>> =
        discovery.subtypes[base].mapNotNull { entry ->
            if (entry.type == base || !indexedIsSubclassOf(entry.type, base)) null else entry.type as KClass<out T>
        }

    public fun objects(): Objects = Objects
    public fun classes(): Classes = Classes
    public fun functions(): Functions = Functions()
    public fun topLevelFunctions(): List<KFunction<*>> = discovery.declarations.toList()

    public inline fun <reified T : Any> classOf(): KClass<T> = T::class
    public inline fun <reified T : Any> constructors(): Collection<KFunction<T>> =
        indexedClassValue(T::class, ClassOperation.CONSTRUCTORS) as Collection<KFunction<T>>
    public fun properties(): CallableQuery<KProperty<*>> = declarations<KProperty<*>>()
    public fun methods(): CallableQuery<KFunction<*>> = declarations<KFunction<*>>()

    @JvmName("propertiesOf")
    public inline fun <reified T : Any> properties(): Collection<KProperty1<T, *>> =
        indexedClassValue(T::class, ClassOperation.MEMBER_PROPERTIES) as Collection<KProperty1<T, *>>
    @JvmName("methodsOf")
    public inline fun <reified T : Any> methods(): Collection<KFunction<*>> =
        indexedClassValue(T::class, ClassOperation.MEMBER_FUNCTIONS) as Collection<KFunction<*>>
    public inline fun <reified T : Any> createInstance(): T = indexedClassValue(T::class, ClassOperation.CREATE_INSTANCE) as T

    public inline fun <reified T : Any> createInstance(arguments: Map<String, Any?>): T =
        preferredConstructor(T::class).callByName(arguments)

    public inline fun <reified T : Any> createInstance(resolve: (KParameter) -> Any?): T {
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
    public data object UseDefault

    public inline fun <reified T : Any, reified F : Function<T>> constructor(): F =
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
public fun <T> KFunction<T>.callByName(arguments: Map<String, Any?>): T {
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
    matchingConstructors(type, indexedEntry(type), signature).singleOrNull()
        ?: throw IllegalArgumentException("Expected one public constructor of $type matching $signature")

public fun <C : KAnnotatedElement> Iterable<C>.withAnnotations(vararg annotations: KClass<out Annotation>): List<C> =
    filter { item -> annotations.isEmpty() || indexedAnnotations(item).any { it.annotationClass in annotations } }

/** Indexed facts and the original KClass for APIs that require a platform reflection implementation. */
@Suppress("UNCHECKED_CAST")
public open class ReflektClass<T : Any> internal constructor(public val kClass: KClass<T>) : KAnnotatedElement {
    internal val entry = catalog.types.getValue(kClass)

    public val isData: Boolean get() = entry.has(ClassOperation.IS_DATA)
    public val isInner: Boolean get() = entry.has(ClassOperation.IS_INNER)
    public val isValue: Boolean get() = entry.has(ClassOperation.IS_VALUE)
    public val isCompanion: Boolean get() = entry.has(ClassOperation.IS_COMPANION)
    public val isOpen: Boolean get() = entry.has(ClassOperation.IS_OPEN)
    public val isFinal: Boolean get() = entry.has(ClassOperation.IS_FINAL)
    public val isSealed: Boolean get() = entry.has(ClassOperation.IS_SEALED)
    public val isAbstract: Boolean get() = entry.has(ClassOperation.IS_ABSTRACT)
    public val isFun: Boolean get() = entry.has(ClassOperation.IS_FUN)
    public val visibility: KVisibility get() = KVisibility.PUBLIC
    public val simpleName: String? get() = kClass.simpleName
    public val qualifiedName: String? get() = kClass.qualifiedName
    public val annotationNames: List<String> get() = entry.annotations
    override val annotations: List<Annotation> get() = indexedClassValue(kClass, ClassOperation.ANNOTATIONS) as List<Annotation>
    public val superclasses: List<KClass<*>> get() = indexedClassValue(kClass, ClassOperation.SUPERCLASSES) as List<KClass<*>>
    public val sealedSubclasses: List<KClass<out T>> get() =
        indexedClassValue(kClass, ClassOperation.SEALED_SUBCLASSES) as List<KClass<out T>>
    public val constructors: Collection<KFunction<T>> get() = indexedConstructors(kClass)
    public val members: Collection<KCallable<*>> get() =
        indexedClassValue(kClass, ClassOperation.MEMBERS) as Collection<KCallable<*>>
    public open val objectInstance: T? get() = null

    override fun equals(other: Any?): Boolean = other is ReflektClass<*> && kClass == other.kClass
    override fun hashCode(): Int = kClass.hashCode()
    override fun toString(): String = kClass.toString()
}

public class ReflektObject<T : Any> internal constructor(type: KClass<T>) : ReflektClass<T>(type) {
    @Suppress("UNCHECKED_CAST")
    override val objectInstance: T get() = checkNotNull(entry.instance).invoke() as T
}

public object Objects {
    public inline fun <reified T : Any> withSuperType(): ObjectQuery<T> = withAnnotations<T>()
    public inline fun <reified T : Any> withAnnotations(vararg annotations: KClass<out Annotation>): ObjectQuery<T> =
        ObjectQuery<T>(listOf(T::class), annotations.toList())
    public fun withSuperTypes(vararg types: KClass<*>): ObjectQuery<Any> = ObjectQuery<Any>(types.toList(), emptyList())
}

public object Classes {
    public inline fun <reified T : Any> withSuperType(): ClassQuery<T> = withAnnotations<T>()
    public inline fun <reified T : Any> withAnnotations(vararg annotations: KClass<out Annotation>): ClassQuery<T> =
        ClassQuery<T>(listOf(T::class), annotations.toList())
    public fun withSuperTypes(vararg types: KClass<*>): ClassQuery<Any> = ClassQuery<Any>(types.toList(), emptyList())
}

public class ObjectQuery<T : Any> @PublishedApi internal constructor(
    @PublishedApi internal val types: List<KClass<*>>,
    @PublishedApi internal val annotations: List<KClass<out Annotation>>,
    @PublishedApi internal val constraints: List<List<KClass<*>>> = emptyList(),
) {
    public inline fun <reified Q : T> withSuperType(): ObjectQuery<Q> =
        ObjectQuery<Q>(listOf(Q::class), annotations, constraints + listOf(types))

    public inline fun <reified Q : T> withAnnotations(vararg names: KClass<out Annotation>): ObjectQuery<Q> =
        ObjectQuery<Q>(listOf(Q::class), annotations + names, constraints + listOf(types))

    public fun toList(): List<ReflektObject<T>> =
        matching<T>(types, constraints, annotations, CLASS_OBJECT).map(::ReflektObject)
    public fun toSet(): Set<ReflektObject<T>> = toList().toSet()
}

public class ClassQuery<T : Any> @PublishedApi internal constructor(
    @PublishedApi internal val types: List<KClass<*>>,
    @PublishedApi internal val annotations: List<KClass<out Annotation>>,
    @PublishedApi internal val constraints: List<List<KClass<*>>> = emptyList(),
    @PublishedApi internal val selection: (ReflektClass<T>) -> Boolean = { true },
) {
    public fun inPackage(name: String): ClassQuery<T> = filter { it.kClass.isInPackage(name) }

    public fun filter(predicate: (ReflektClass<T>) -> Boolean): ClassQuery<T> =
        ClassQuery<T>(types, annotations, constraints) { selection(it) && predicate(it) }

    public fun withAnnotations(vararg names: KClass<out Annotation>): ClassQuery<T> =
        ClassQuery(types, annotations + names, constraints, selection)

    public inline fun <reified Q : T> withSuperType(): ClassQuery<Q> =
        ClassQuery<Q>(listOf(Q::class), annotations, constraints + listOf(types)) { @Suppress("UNCHECKED_CAST") selection(it as ReflektClass<T>) }

    @JvmName("withAnnotationsOf")
    public inline fun <reified Q : T> withAnnotations(vararg names: KClass<out Annotation>): ClassQuery<Q> =
        ClassQuery<Q>(listOf(Q::class), annotations + names, constraints + listOf(types)) { @Suppress("UNCHECKED_CAST") selection(it as ReflektClass<T>) }

    public fun toList(): List<ReflektClass<T>> =
        matching<T>(types, constraints, annotations, CLASS_CONCRETE).map(::ReflektClass).filter(selection)
    public fun toSet(): Set<ReflektClass<T>> = toList().toSet()

    public inline fun <reified F : Function<*>> constructors(): List<F> =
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
        discovery.subtypes[base].filter { indexedIsSubclassOf(it.type, base) }
    }
    return candidates.asSequence().filter { entry ->
        entry.has(kind) && entry.annotations.matches(annotations) &&
            // An empty vararg has no candidates of its own. A later reified call supplies the first base.
            constraints.all { group -> group.isEmpty() || group.any { indexedIsSubclassOf(entry.type, it) } }
    }.map { it.type as KClass<T> }.distinct().toList()
}

@PublishedApi
internal fun matchingConstructors(types: List<ReflektClass<*>>, signature: KType): List<KFunction<*>> =
    types.flatMap { matchingConstructors(it.kClass, it.entry, signature) }

private fun matchingConstructors(type: KClass<*>, entry: TypeEntry?, signature: KType): List<KFunction<*>> {
    val concrete = entry?.has(CLASS_CONCRETE)
        ?: (type.java.modifiers and java.lang.reflect.Modifier.ABSTRACT == 0)
    if (!concrete) return emptyList()
    entry?.matchingConstructors { fn, actual -> fn.matches(signature, actual) }?.let { return it }
    // A formerly static nested class can acquire a generic outer receiver without changing
    // its JVM constructor descriptor. The frozen result type then has the wrong arity.
    if (entry?.has(ClassOperation.IS_INNER) == true) {
        val result = signature.arguments.lastOrNull()?.type
        val arity = entry.details.starProjectedType?.arguments?.size
        if (arity != null && result?.classifier == type && result.arguments.size != arity) return emptyList()
    }
    return indexedConstructors(type).filter { it.visibility == KVisibility.PUBLIC && it.matches(signature) }
}

public class Functions {
    public inline fun <reified F : Function<*>> withAnnotations(vararg annotations: KClass<out Annotation>): FunctionQuery<F> =
        FunctionQuery<F>(typeOf<F>(), annotations.toList())
}

public class FunctionQuery<F : Function<*>> @PublishedApi internal constructor(
    private val signature: KType,
    private val annotations: List<KClass<out Annotation>>,
) {
    @Suppress("UNCHECKED_CAST")
    public fun toList(): List<F> = discovery.functions.filter {
        it.annotations.matches(annotations) && it.matches(signature)
    }.map { it.function as F }
    public fun toSet(): Set<F> = toList().toSet()
}

public object SmartReflekt {
    public inline fun <reified T : Any> classes(): Selection<ReflektClass<T>> =
        Selection { Reflekt.classes().withSuperType<T>().toList() }
    public inline fun <reified T : Any> objects(): Selection<ReflektObject<T>> =
        Selection { Reflekt.objects().withSuperType<T>().toList() }
    public inline fun <reified F : Function<*>> functions(): FunctionSelection<F> = FunctionSelection<F>(typeOf<F>())
}

public class Selection<T> @PublishedApi internal constructor(private val values: () -> List<T>) {
    public fun filter(predicate: (T) -> Boolean): Selection<T> = Selection { values().filter(predicate) }
    public fun resolve(): List<T> = values()
}

public class FunctionSelection<F : Function<*>> @PublishedApi internal constructor(
    private val signature: KType,
    private val predicates: List<(KFunction<*>) -> Boolean> = emptyList(),
) {
    public fun filter(predicate: (KFunction<*>) -> Boolean): FunctionSelection<F> =
        FunctionSelection<F>(signature, predicates + predicate)

    @Suppress("UNCHECKED_CAST")
    public fun resolve(): List<F> = discovery.functions.filter { fn ->
        fn.matches(signature) && predicates.all { it(fn.function) }
    }.map { it.function as F }
}
