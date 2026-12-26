package io.heapy.reflekt

import io.heapy.reflekt.resolution.Unavailable
import io.heapy.reflekt.resolution.resolve
import kotlin.reflect.*
import kotlin.reflect.full.*

@Suppress("UNCHECKED_CAST")
private fun selectMember(type: KClass<*>, name: String) =
    (indexedClassValue(type, ClassOperation.MEMBERS) as Collection<KCallable<*>>).single { it.name == name }

fun indexedSingleMember(type: KClass<*>, name: String): KCallable<*> =
    lookup.entry(type)?.members?.byName?.get(name)?.reference ?: selectMember(type, name)

fun indexedSingleConstructor(type: KClass<*>): KFunction<*> =
    lookup.entry(type)?.constructors?.single?.reference as? KFunction<*>
        ?: indexedConstructors(type).single()

// Only an immediately invoked result can skip projecting the original reference back to the caller.
fun indexedMemberTarget(type: KClass<*>, name: String): KCallable<*> =
    lookup.entry(type)?.members?.byName?.get(name) ?: indexedCallable(selectMember(type, name))

fun indexedConstructorTarget(type: KClass<*>): KCallable<*> =
    lookup.entry(type)?.constructors?.single ?: indexedCallable(indexedConstructors(type).single())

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
    val entry = lookup.entry(type) ?: return platformClassValue(type, operation)
    val result = entry.resolve(operation)
    return if (result === Unavailable) platformClassValue(type, operation) else result
}

private fun platformClassValue(type: KClass<*>, operation: ClassOperation): Any? = when (operation) {
    ClassOperation.STATIC_FUNCTIONS -> type.staticFunctions
    ClassOperation.STATIC_PROPERTIES -> type.staticProperties
    ClassOperation.IS_DATA -> type.isData
    ClassOperation.IS_INNER -> type.isInner
    ClassOperation.IS_VALUE -> type.isValue
    ClassOperation.IS_COMPANION -> type.isCompanion
    ClassOperation.IS_OPEN -> type.isOpen
    ClassOperation.IS_FINAL -> type.isFinal
    ClassOperation.IS_SEALED -> type.isSealed
    ClassOperation.IS_ABSTRACT -> type.isAbstract
    ClassOperation.IS_FUN -> type.isFun
    ClassOperation.VISIBILITY -> type.visibility
    ClassOperation.OBJECT_INSTANCE -> type.objectInstance
    ClassOperation.ANNOTATIONS -> type.annotations
    ClassOperation.PRIMARY_CONSTRUCTOR -> type.primaryConstructor
    ClassOperation.CONSTRUCTORS -> type.constructors
    ClassOperation.CREATE_INSTANCE -> type.createInstance()
    ClassOperation.MEMBERS -> type.members
    ClassOperation.DECLARED_MEMBERS -> type.declaredMembers
    ClassOperation.FUNCTIONS -> type.functions
    ClassOperation.DECLARED_FUNCTIONS -> type.declaredFunctions
    ClassOperation.MEMBER_PROPERTIES -> type.memberProperties
    ClassOperation.DECLARED_MEMBER_PROPERTIES -> type.declaredMemberProperties
    ClassOperation.MEMBER_FUNCTIONS -> type.memberFunctions
    ClassOperation.DECLARED_MEMBER_FUNCTIONS -> type.declaredMemberFunctions
    ClassOperation.MEMBER_EXTENSION_PROPERTIES -> type.memberExtensionProperties
    ClassOperation.DECLARED_MEMBER_EXTENSION_PROPERTIES -> type.declaredMemberExtensionProperties
    ClassOperation.MEMBER_EXTENSION_FUNCTIONS -> type.memberExtensionFunctions
    ClassOperation.DECLARED_MEMBER_EXTENSION_FUNCTIONS -> type.declaredMemberExtensionFunctions
    ClassOperation.TYPE_PARAMETERS -> type.typeParameters
    ClassOperation.STAR_PROJECTED_TYPE -> type.starProjectedType
    ClassOperation.SUPERTYPES -> type.supertypes
    ClassOperation.ALL_SUPERTYPES -> type.allSupertypes
    ClassOperation.SUPERCLASSES -> type.superclasses
    ClassOperation.ALL_SUPERCLASSES -> type.allSuperclasses
    ClassOperation.NESTED_CLASSES -> type.nestedClasses
    ClassOperation.SEALED_SUBCLASSES -> type.sealedSubclasses
    ClassOperation.COMPANION_OBJECT -> type.companionObject
    ClassOperation.COMPANION_OBJECT_INSTANCE -> type.companionObjectInstance
}

@Suppress("UNCHECKED_CAST")
internal fun <T : Any> indexedConstructors(type: KClass<T>) =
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
    if (annotations.isNotEmpty()) return classifier.createType(arguments, nullable, annotations)
    if (classifier is KClass<*>) {
        val parameters = lookup.entry(classifier)?.details?.typeParameters
        if (parameters != null) require(arguments.size == parameters.size) {
            "$classifier expects ${parameters.size} type arguments, got ${arguments.size}"
        }
        val projections = arguments.toTypedArray()
        return if (nullable) kotlin.jvm.internal.Reflection.nullableTypeOf(classifier.java, *projections)
            else kotlin.jvm.internal.Reflection.typeOf(classifier.java, *projections)
    }
    require(arguments.isEmpty())
    return if (nullable) kotlin.jvm.internal.Reflection.nullableTypeOf(classifier)
        else kotlin.jvm.internal.Reflection.typeOf(classifier)
}

inline fun <reified A : Annotation> indexedFindAnnotations(element: KAnnotatedElement): List<A> =
    indexedAnnotationsOf(element, A::class)

@Suppress("UNCHECKED_CAST")
fun <A : Annotation> indexedAnnotationsOf(element: KAnnotatedElement, annotation: KClass<A>): List<A> {
    if (element is KClass<*> && lookup.entry(element)?.details?.annotations == null) {
        return element.findAnnotations(annotation)
    }
    return indexedAnnotations(element).filter { annotation.isInstance(it) } as List<A>
}
