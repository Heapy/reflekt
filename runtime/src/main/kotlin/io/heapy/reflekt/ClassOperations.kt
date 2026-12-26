package io.heapy.reflekt

import io.heapy.reflekt.resolution.Unavailable
import io.heapy.reflekt.resolution.resolve
import io.heapy.reflekt.resolution.uniqueMember
import io.heapy.reflekt.resolution.uniqueConstructor
import kotlin.reflect.*
import io.heapy.reflekt.platform.fallback
import io.heapy.reflekt.types.projectType

@Suppress("UNCHECKED_CAST")
private fun selectMember(type: KClass<*>, name: String) =
    (indexedClassValue(type, ClassOperation.MEMBERS) as Collection<KCallable<*>>).single { it.name == name }

fun indexedSingleMember(type: KClass<*>, name: String): KCallable<*> =
    lookup.entry(type)?.uniqueMember(name, invoke = false) ?: selectMember(type, name)

fun indexedSingleConstructor(type: KClass<*>): KFunction<*> =
    lookup.entry(type)?.uniqueConstructor(invoke = false)
        ?: indexedConstructors(type).single()

// Only an immediately invoked result can skip projecting the original reference back to the caller.
fun indexedMemberTarget(type: KClass<*>, name: String): KCallable<*> =
    lookup.entry(type)?.uniqueMember(name, invoke = true) ?: indexedCallable(selectMember(type, name))

fun indexedConstructorTarget(type: KClass<*>): KCallable<*> =
    lookup.entry(type)?.uniqueConstructor(invoke = true) ?: indexedCallable(indexedConstructors(type).single())

fun indexedClassFlag(type: KClass<*>, flag: Int): Boolean = lookup.entry(type)?.has(flag) ?: when (flag) {
    ClassModifiers.FINAL -> type.isFinal
    ClassModifiers.OPEN -> type.isOpen
    ClassModifiers.ABSTRACT -> type.isAbstract
    ClassModifiers.SEALED -> type.isSealed
    ClassModifiers.INNER -> type.isInner
    ClassModifiers.COMPANION -> type.isCompanion
    ClassModifiers.DATA -> type.isData
    ClassModifiers.FUN -> type.isFun
    ClassModifiers.VALUE -> type.isValue
    else -> error("Unknown class flag $flag")
}

/** The compiler supplies a constant operation and preserves the result type of the original call. */
fun indexedClassValue(type: KClass<*>, operation: ClassOperation): Any? {
    val entry = lookup.entry(type) ?: return fallback.classValue(type, operation)
    val result = entry.resolve(operation)
    return if (result === Unavailable) fallback.classValue(type, operation) else result
}

@Suppress("UNCHECKED_CAST")
public fun <T : Any> indexedConstructors(type: KClass<T>): Collection<KFunction<T>> =
    indexedClassValue(type, ClassOperation.CONSTRUCTORS) as Collection<KFunction<T>>

fun indexedIsSubclassOf(type: KClass<*>, base: KClass<*>) =
    base.javaObjectType.isAssignableFrom(type.javaObjectType)

fun indexedIsSuperclassOf(type: KClass<*>, child: KClass<*>) = indexedIsSubclassOf(child, type)

fun indexedSafeCast(type: KClass<*>, value: Any?) = value.takeIf(type::isInstance)

@Suppress("UNCHECKED_CAST")
fun indexedAnnotations(element: KAnnotatedElement): List<Annotation> = when (element) {
    is KClass<*> -> indexedClassValue(element, ClassOperation.ANNOTATIONS) as List<Annotation>
    is KCallable<*> -> indexedCallable(element).annotations
    else -> element.annotations
}

inline fun <reified A : Annotation> indexedFindAnnotation(element: KAnnotatedElement) =
    indexedAnnotations(element).firstOrNull { it is A } as A?

inline fun <reified A : Annotation> indexedHasAnnotation(element: KAnnotatedElement) =
    indexedFindAnnotation<A>(element) != null

fun indexedCreateType(
    classifier: KClassifier, arguments: List<KTypeProjection> = emptyList(),
    nullable: Boolean = false, annotations: List<Annotation> = emptyList(),
): KType {
    if (annotations.isNotEmpty()) return fallback.createType(classifier, arguments, nullable, annotations)
    return projectType(classifier, arguments, nullable)
}

inline fun <reified A : Annotation> indexedFindAnnotations(element: KAnnotatedElement): List<A> =
    indexedAnnotationsOf(element, A::class)

@Suppress("UNCHECKED_CAST")
fun <A : Annotation> indexedAnnotationsOf(element: KAnnotatedElement, annotation: KClass<A>): List<A> {
    if (element is KClass<*> && lookup.entry(element)?.details?.annotations == null) {
        return fallback.annotations(element, annotation)
    }
    return indexedAnnotations(element).filter { annotation.isInstance(it) } as List<A>
}
