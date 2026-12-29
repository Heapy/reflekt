package io.heapy.reflekt.runtime

import io.heapy.reflekt.index.availableFallback
import io.heapy.reflekt.index.fallback
import io.heapy.reflekt.index.indexedEntry
import io.heapy.reflekt.model.*
import io.heapy.reflekt.resolution.annotationMatches
import io.heapy.reflekt.resolution.indexedCallable
import io.heapy.reflekt.resolution.resolve
import io.heapy.reflekt.resolution.uniqueConstructor
import io.heapy.reflekt.resolution.uniqueMember
import io.heapy.reflekt.selection.Unavailable
import io.heapy.reflekt.types.isKotlinSubclass
import io.heapy.reflekt.types.projectType
import io.heapy.reflekt.types.resolveSubtype
import io.heapy.reflekt.metadata.annotationSource
import io.heapy.reflekt.metadata.isPlatformClass
import kotlin.jvm.internal.TypeReference
import kotlin.reflect.*

private fun KClass<*>.platformEntry() = if (isPlatformClass()) indexedEntry(this) else null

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

public fun indexedClassFlag(type: KClass<*>, flag: Int): Boolean = type.platformEntry()?.has(flag) ?: when (flag) {
    CLASS_FINAL -> type.isFinal
    CLASS_OPEN -> type.isOpen
    CLASS_ABSTRACT -> type.isAbstract
    CLASS_SEALED -> type.isSealed
    CLASS_INNER -> type.isInner
    CLASS_COMPANION -> type.isCompanion
    CLASS_DATA -> type.isData
    CLASS_FUN -> type.isFun
    CLASS_VALUE -> type.isValue
    else -> error("Unknown class flag $flag")
}

/** The compiler supplies a constant operation and preserves the result type of the original call. */
public fun indexedClassValue(type: KClass<*>, operation: ClassOperation): Any? {
    if (!type.isPlatformClass()) return type.customValue(operation)
    val entry = indexedEntry(type) ?: return fallback(type).classValue(type, operation)
    val result = entry.resolve(operation)
    return if (result === Unavailable) fallback(type).classValue(type, operation) else result
}

// Only extensions require a reflection backend. Interface calls must preserve the receiver's getters.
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
    ClassOperation.TYPE_PARAMETERS -> typeParameters
    ClassOperation.SUPERTYPES -> supertypes
    ClassOperation.SUPERCLASSES -> supertypes.mapNotNull { it.classifier as? KClass<*> }
    ClassOperation.STAR_PROJECTED_TYPE -> availableFallback(this)?.classValue(this, operation)
        ?: TypeReference(this, emptyList(), false)
    ClassOperation.NESTED_CLASSES -> nestedClasses
    ClassOperation.SEALED_SUBCLASSES -> sealedSubclasses
    else -> fallback.classValue(this, operation)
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
    if (annotations.isNotEmpty()) return fallback(classifier).createType(classifier, arguments, nullable, annotations)
    if (classifier is KClass<*> && !classifier.isPlatformClass()) {
        val full = availableFallback(classifier)
        if (full != null) return full.createType(classifier, arguments, nullable, annotations)
    }
    return projectType(classifier, arguments, nullable)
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
