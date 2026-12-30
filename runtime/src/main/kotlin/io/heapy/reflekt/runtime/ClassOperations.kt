package io.heapy.reflekt.runtime

import io.heapy.reflekt.index.availableFallback
import io.heapy.reflekt.index.fallback
import io.heapy.reflekt.index.indexedEntry
import io.heapy.reflekt.model.*
import io.heapy.reflekt.resolution.annotationMatches
import io.heapy.reflekt.resolution.indexedCallable
import io.heapy.reflekt.resolution.indexedFunction
import io.heapy.reflekt.resolution.readClassFlag
import io.heapy.reflekt.resolution.resolve
import io.heapy.reflekt.resolution.uniqueConstructor
import io.heapy.reflekt.resolution.uniqueMember
import io.heapy.reflekt.selection.Unavailable
import io.heapy.reflekt.types.customSupertypes
import io.heapy.reflekt.types.isKotlinSubclass
import io.heapy.reflekt.types.projectType
import io.heapy.reflekt.types.resolveSubtype
import io.heapy.reflekt.metadata.annotationSource
import io.heapy.reflekt.metadata.isPlatformClass
import kotlin.jvm.internal.ClassReference
import kotlin.jvm.internal.TypeReference
import kotlin.reflect.*

private fun KClass<*>.platformEntry() = if (isPlatformClass()) indexedEntry(this) else null

// JVM primitives, arrays and java.* classes cannot be Kotlin companion declarations.
// Only the stdlib mirror needs this fact. A custom KClass controls its own flag.
private fun KClass<*>.excludesCompanion(): Boolean {
    if (this !is ClassReference) return false
    val type = java
    return type.isPrimitive || type.isArray || type.name.startsWith("java.")
}

@Suppress("UNCHECKED_CAST")
private fun selectMember(type: KClass<*>, name: String) =
    (indexedClassValue(type, ClassOperation.MEMBERS) as Collection<KCallable<*>>).single { it.name == name }

public fun indexedSingleMember(type: KClass<*>, name: String): KCallable<*> =
    type.platformEntry()?.uniqueMember(name, invoke = false) ?: selectMember(type, name)

public fun indexedSingleConstructor(type: KClass<*>): KFunction<*> =
    type.platformEntry()?.uniqueConstructor(invoke = false)
        ?: indexedConstructors(type).single()

// Only an immediately invoked result can skip projecting the original reference back to the caller.
public fun indexedMemberTarget(type: KClass<*>, name: String): KCallable<*> =
    type.platformEntry()?.uniqueMember(name, invoke = true) ?: indexedCallable(selectMember(type, name))

public fun indexedConstructorTarget(type: KClass<*>): KCallable<*> =
    type.platformEntry()?.uniqueConstructor(invoke = true) ?: indexedCallable(indexedConstructors(type).single())

public fun indexedClassFlag(type: KClass<*>, flag: Int): Boolean = type.platformEntry()?.readClassFlag(flag) ?: when (flag) {
    CLASS_FINAL -> type.isFinal
    CLASS_OPEN -> type.isOpen
    CLASS_ABSTRACT -> type.isAbstract
    CLASS_SEALED -> type.isSealed
    CLASS_INNER -> type.isInner
    CLASS_COMPANION -> !type.excludesCompanion() && type.isCompanion
    CLASS_DATA -> type.isData
    CLASS_FUN -> type.isFun
    CLASS_VALUE -> type.isValue
    else -> error("Unknown class flag $flag")
}

/** The compiler supplies a constant operation and preserves the result type of the original call. */
public fun indexedClassValue(type: KClass<*>, operation: ClassOperation): Any? {
    if (!type.isPlatformClass()) return type.customValue(operation)
    val entry = indexedEntry(type)
    if (entry == null) {
        if (operation == ClassOperation.IS_COMPANION && type.excludesCompanion()) return false
        return fallback(type).classValue(type, operation)
    }
    val result = entry.resolve(operation)
    return if (result === Unavailable) fallback(type).classValue(type, operation) else result
}

// Interface calls must preserve the receiver's getters, even when it exposes an indexed JVM class.
private fun KClass<*>.customValue(operation: ClassOperation): Any? = when (operation) {
    ClassOperation.IS_DATA -> isData
    ClassOperation.IS_INNER -> isInner
    ClassOperation.IS_VALUE -> isValue
    ClassOperation.IS_COMPANION -> isCompanion
    ClassOperation.IS_OPEN -> isOpen
    ClassOperation.IS_FINAL -> isFinal
    ClassOperation.IS_SEALED -> isSealed
    ClassOperation.IS_ABSTRACT -> isAbstract
    ClassOperation.IS_FUN -> isFun
    ClassOperation.VISIBILITY -> visibility
    ClassOperation.OBJECT_INSTANCE -> objectInstance
    ClassOperation.ANNOTATIONS -> annotations
    ClassOperation.CONSTRUCTORS -> constructors
    ClassOperation.MEMBERS -> members
    ClassOperation.FUNCTIONS -> members.filterIsInstance<KFunction<*>>()
    ClassOperation.TYPE_PARAMETERS -> typeParameters
    ClassOperation.SUPERTYPES -> supertypes
    ClassOperation.SUPERCLASSES -> supertypes.mapNotNull { it.classifier as? KClass<*> }
    ClassOperation.ALL_SUPERTYPES, ClassOperation.ALL_SUPERCLASSES,
    ClassOperation.STAR_PROJECTED_TYPE, ClassOperation.CREATE_INSTANCE,
    ClassOperation.COMPANION_OBJECT, ClassOperation.COMPANION_OBJECT_INSTANCE -> customExtension(operation)
    ClassOperation.NESTED_CLASSES -> nestedClasses
    ClassOperation.SEALED_SUBCLASSES -> sealedSubclasses
    else -> fallback.classValue(this, operation)
}

private fun KClass<*>.customExtension(operation: ClassOperation): Any? {
    val full = availableFallback(this)
    if (full != null) return full.classValue(this, operation)
    return when (operation) {
        ClassOperation.STAR_PROJECTED_TYPE -> TypeReference(this, emptyList(), false)
        ClassOperation.ALL_SUPERTYPES, ClassOperation.ALL_SUPERCLASSES -> {
            val parents = customSupertypes(this) ?: return fallback.classValue(this, operation)
            if (operation == ClassOperation.ALL_SUPERTYPES) parents else parents.map { it.classifier as KClass<*> }
        }
        ClassOperation.CREATE_INSTANCE -> {
            val constructor = constructors.asSequence().map(::indexedFunction)
                .singleOrNull { function -> function.parameters.all { it.isOptional } }
                ?: throw IllegalArgumentException("Class should have a single no-arg constructor: $this")
            constructor.callBy(emptyMap())
        }
        ClassOperation.COMPANION_OBJECT, ClassOperation.COMPANION_OBJECT_INSTANCE -> {
            val companion = nestedClasses.firstOrNull { indexedClassFlag(it, CLASS_COMPANION) } ?: return null
            if (operation == ClassOperation.COMPANION_OBJECT) companion
            else indexedClassValue(companion, ClassOperation.OBJECT_INSTANCE)
        }
        else -> error("Unexpected class extension $operation")
    }
}

@Suppress("UNCHECKED_CAST")
public fun <T : Any> indexedConstructors(type: KClass<T>): Collection<KFunction<T>> =
    indexedClassValue(type, ClassOperation.CONSTRUCTORS) as Collection<KFunction<T>>

public fun indexedIsSubclassOf(type: KClass<*>, base: KClass<*>): Boolean =
    isKotlinSubclass(type, base)

public fun indexedIsSuperclassOf(type: KClass<*>, child: KClass<*>): Boolean = indexedIsSubclassOf(child, type)

public fun indexedSafeCast(type: KClass<*>, value: Any?): Any? = value.takeIf(type::isInstance)

@Suppress("UNCHECKED_CAST")
public fun indexedAnnotations(element: KAnnotatedElement): List<Annotation> = when (element) {
    is KClass<*> -> indexedClassValue(element, ClassOperation.ANNOTATIONS) as List<Annotation>
    is KCallable<*> -> indexedCallable(element).annotations
    else -> element.annotationSource().annotations
}

public inline fun <reified A : Annotation> indexedFindAnnotation(element: KAnnotatedElement): A? =
    indexedAnnotations(element).firstOrNull { it is A } as A?

public inline fun <reified A : Annotation> indexedHasAnnotation(element: KAnnotatedElement): Boolean =
    indexedFindAnnotation<A>(element) != null

public fun indexedCreateType(
    classifier: KClassifier, arguments: List<KTypeProjection> = emptyList(),
    nullable: Boolean = false, annotations: List<Annotation> = emptyList(),
): KType {
    if (classifier is KClass<*> && !classifier.isPlatformClass()) {
        val full = availableFallback(classifier)
        if (full != null) return full.createType(classifier, arguments, nullable, annotations)
    }
    // Validate the arity before observing annotations. Reuse the validated snapshot for Full.
    val projected = projectType(classifier, arguments, nullable)
    if (annotations.isEmpty()) return projected
    return fallback(classifier).createType(classifier, projected.arguments, nullable, annotations)
}

public inline fun <reified A : Annotation> indexedFindAnnotations(element: KAnnotatedElement): List<A> =
    indexedAnnotationsOf(element, A::class)

public fun <A : Annotation> indexedAnnotationsOf(element: KAnnotatedElement, annotation: KClass<A>): List<A> =
    annotationMatches(element.annotationSource(), annotation)

/** ABI for lowered KClass.cast. The receiver check works with the stdlib's JVM class reference. */
@Suppress("UNCHECKED_CAST")
public fun <T : Any> checkedCast(type: KClass<T>, value: Any?): T {
    if (!type.isInstance(value)) throw TypeCastException("Value cannot be cast to ${type.qualifiedName}")
    return value as T
}

public fun indexedIsSupertypeOf(type: KType, other: KType): Boolean = indexedIsSubtypeOf(other, type)

public fun indexedIsSubtypeOf(type: KType, other: KType): Boolean =
    resolveSubtype(type, other) ?: (type.classifier?.let(::fallback) ?: fallback).isSubtype(type, other)
