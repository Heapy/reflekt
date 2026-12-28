package io.heapy.reflekt.runtime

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
import kotlin.jvm.internal.TypeReference
import kotlin.reflect.*

@Suppress("UNCHECKED_CAST")
private fun selectMember(type: KClass<*>, name: String) =
    (indexedClassValue(type, ClassOperation.MEMBERS) as Collection<KCallable<*>>).single { it.name == name }

public fun indexedSingleMember(type: KClass<*>, name: String): KCallable<*> =
    indexedEntry(type)?.uniqueMember(name, invoke = false) ?: selectMember(type, name)

public fun indexedSingleConstructor(type: KClass<*>): KFunction<*> =
    indexedEntry(type)?.uniqueConstructor(invoke = false)
        ?: indexedConstructors(type).single()

// Only an immediately invoked result can skip projecting the original reference back to the caller.
public fun indexedMemberTarget(type: KClass<*>, name: String): KCallable<*> =
    indexedEntry(type)?.uniqueMember(name, invoke = true) ?: indexedCallable(selectMember(type, name))

public fun indexedConstructorTarget(type: KClass<*>): KCallable<*> =
    indexedEntry(type)?.uniqueConstructor(invoke = true) ?: indexedCallable(indexedConstructors(type).single())

public fun indexedClassFlag(type: KClass<*>, flag: Int): Boolean = indexedEntry(type)?.has(flag) ?: when (flag) {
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
    val entry = indexedEntry(type) ?: return fallback(type).classValue(type, operation)
    val result = entry.resolve(operation)
    return if (result === Unavailable) fallback(type).classValue(type, operation) else result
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

private fun KAnnotatedElement.annotationSource(): KAnnotatedElement =
    if (this is TypeReference) arguments as? KAnnotatedElement ?: this else this

public inline fun <reified A : Annotation> indexedFindAnnotation(element: KAnnotatedElement): A? =
    indexedAnnotations(element).firstOrNull { it is A } as A?

public inline fun <reified A : Annotation> indexedHasAnnotation(element: KAnnotatedElement): Boolean =
    indexedFindAnnotation<A>(element) != null

public fun indexedCreateType(
    classifier: KClassifier, arguments: List<KTypeProjection> = emptyList(),
    nullable: Boolean = false, annotations: List<Annotation> = emptyList(),
): KType {
    if (annotations.isNotEmpty()) return fallback(classifier).createType(classifier, arguments, nullable, annotations)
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
