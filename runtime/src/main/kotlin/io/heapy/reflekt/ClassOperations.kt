package io.heapy.reflekt

import kotlin.reflect.*
import kotlin.reflect.full.*

// Null also marks an overloaded name. Only a single unambiguous public handle can skip single().
internal inline fun <T, R : Any> uniqueNames(
    items: Collection<T>, name: (T) -> String, share: (T) -> R?,
): Map<String, R?> {
    val result = HashMap<String, R?>(items.size)
    for (item in items) {
        val key = name(item)
        result[key] = if (key in result) null else share(item)
    }
    return result
}

@Suppress("UNCHECKED_CAST")
private fun selectMember(type: KClass<*>, name: String) =
    (indexedClassValue(type, "members") as Collection<KCallable<*>>).single { it.name == name }

fun indexedSingleMember(type: KClass<*>, name: String): KCallable<*> =
    lookup.entry(type)?.details?.byName?.get(name)?.reference ?: selectMember(type, name)

fun indexedSingleConstructor(type: KClass<*>): KFunction<*> =
    lookup.entry(type)?.constructorDetails?.singleConstructor?.reference as? KFunction<*>
        ?: indexedConstructors(type).single()

// Only an immediately invoked result can skip projecting the original reference back to the caller.
fun indexedMemberTarget(type: KClass<*>, name: String): KCallable<*> =
    lookup.entry(type)?.details?.byName?.get(name) ?: indexedCallable(selectMember(type, name))

fun indexedConstructorTarget(type: KClass<*>): KCallable<*> =
    lookup.entry(type)?.constructorDetails?.singleConstructor ?: indexedCallable(indexedConstructors(type).single())

fun indexedClassFlag(type: KClass<*>, flag: Int): Boolean = lookup.entry(type)?.has(flag) ?: when (flag) {
    Modifiers.FINAL -> type.isFinal
    Modifiers.OPEN -> type.isOpen
    Modifiers.ABSTRACT -> type.isAbstract
    Modifiers.SEALED -> type.isSealed
    Modifiers.INNER -> type.isInner
    Modifiers.COMPANION -> type.isCompanion
    Modifiers.DATA -> type.isData
    Modifiers.FUN -> type.isFun
    Modifiers.VALUE -> type.isValue
    else -> error("Unknown class flag $flag")
}

/** The compiler supplies a constant operation and preserves the result type of the original call. */
fun indexedClassValue(type: KClass<*>, operation: String): Any? {
    val entry = lookup.entry(type)
    if (entry != null) {
        when (operation) {
            "staticFunctions", "staticProperties" -> return emptyList<Nothing>()
            "isData" -> return entry.has(Modifiers.DATA)
            "isInner" -> return entry.has(Modifiers.INNER)
            "isValue" -> return entry.has(Modifiers.VALUE)
            "isCompanion" -> return entry.has(Modifiers.COMPANION)
            "isOpen" -> return entry.has(Modifiers.OPEN)
            "isFinal" -> return entry.has(Modifiers.FINAL)
            "isSealed" -> return entry.has(Modifiers.SEALED)
            "isAbstract" -> return entry.has(Modifiers.ABSTRACT)
            "isFun" -> return entry.has(Modifiers.FUN)
            "visibility" -> return KVisibility.PUBLIC
            "objectInstance" -> return entry.instance?.invoke()
            "companionObjectInstance" -> {
                val companion = indexedClassValue(type, "companionObject") as KClass<*>? ?: return null
                return indexedClassValue(companion, "objectInstance")
            }
            "createInstance" -> {
                val constructors = indexedConstructors(type).map(::indexedFunction)
                val ctor = constructors.singleOrNull { it.parameters.all(KParameter::isOptional) }
                    ?: throw IllegalArgumentException("Expected one constructor with no required parameters for $type")
                return ctor.callBy(emptyMap())
            }
        }
        val details = when (operation) {
            "constructors", "primaryConstructor" -> entry.constructorDetails
            else -> entry.details
        }
        details.publicLists[operation]?.let { return it }
        if (operation in details.values) {
            val value = details.values[operation]
            return if (value is KCallable<*>) details.expose(value) else value
        }
        if (operation == "constructors" && "completeConstructors" in details.values) {
            return details.select(operation) { _, fn -> "constructor" in fn.flags }
        }
        val complete = when {
            operation == "members" || operation == "declaredMembers" ->
                "completeProperties" in details.values && "completeFunctions" in details.values
            operation.endsWith("Properties") -> "completeProperties" in details.values
            operation.endsWith("Functions") || operation == "functions" -> "completeFunctions" in details.values
            else -> false
        }
        if (complete) {
            val declared = operation.startsWith("declared")
            val extension = operation.contains("Extension")
            return details.select(operation) { ref, fn ->
                "constructor" !in fn.flags && (!declared || "declared" in fn.flags) && when {
                    operation == "members" || operation == "declaredMembers" -> true
                    operation == "functions" || operation == "declaredFunctions" -> ref is KFunction<*>
                    ("extension" in fn.flags) != extension -> false
                    operation.endsWith("Properties") -> ref is KProperty<*>
                    operation.endsWith("Functions") -> ref is KFunction<*>
                    else -> return platformClassValue(type, operation)
                }
            }
        }
    }
    return platformClassValue(type, operation)
}

// Only share read-only lists of public references. A restricted handle carries its own access grant.
private inline fun Details.select(
    operation: String, matches: (KCallable<*>, GeneratedFunction) -> Boolean,
): List<KCallable<*>> {
    val result = buildList {
        for ((reference, fn) in functions) if (matches(reference, fn)) add(expose(reference))
    }
    if (result.any(::hasAccessGrant)) return result
    return publicLists.putIfAbsent(operation, result) ?: result
}

private fun platformClassValue(type: KClass<*>, operation: String): Any? = when (operation) {
    "staticFunctions" -> type.staticFunctions
    "staticProperties" -> type.staticProperties
    "isData" -> type.isData
    "isInner" -> type.isInner
    "isValue" -> type.isValue
    "isCompanion" -> type.isCompanion
    "isOpen" -> type.isOpen
    "isFinal" -> type.isFinal
    "isSealed" -> type.isSealed
    "isAbstract" -> type.isAbstract
    "isFun" -> type.isFun
    "visibility" -> type.visibility
    "objectInstance" -> type.objectInstance
    "annotations" -> type.annotations
    "primaryConstructor" -> type.primaryConstructor
    "constructors" -> type.constructors
    "createInstance" -> type.createInstance()
    "members" -> type.members
    "declaredMembers" -> type.declaredMembers
    "functions" -> type.functions
    "declaredFunctions" -> type.declaredFunctions
    "memberProperties" -> type.memberProperties
    "declaredMemberProperties" -> type.declaredMemberProperties
    "memberFunctions" -> type.memberFunctions
    "declaredMemberFunctions" -> type.declaredMemberFunctions
    "memberExtensionProperties" -> type.memberExtensionProperties
    "declaredMemberExtensionProperties" -> type.declaredMemberExtensionProperties
    "memberExtensionFunctions" -> type.memberExtensionFunctions
    "declaredMemberExtensionFunctions" -> type.declaredMemberExtensionFunctions
    "typeParameters" -> type.typeParameters
    "starProjectedType" -> type.starProjectedType
    "supertypes" -> type.supertypes
    "allSupertypes" -> type.allSupertypes
    "superclasses" -> type.superclasses
    "allSuperclasses" -> type.allSuperclasses
    "nestedClasses" -> type.nestedClasses
    "sealedSubclasses" -> type.sealedSubclasses
    "companionObject" -> type.companionObject
    "companionObjectInstance" -> type.companionObjectInstance
    else -> error("Unknown KClass operation $operation")
}

@Suppress("UNCHECKED_CAST")
internal fun <T : Any> indexedConstructors(type: KClass<T>) =
    indexedClassValue(type, "constructors") as Collection<KFunction<T>>

fun indexedIsSubclassOf(type: KClass<*>, base: KClass<*>) =
    base.javaObjectType.isAssignableFrom(type.javaObjectType)

fun indexedIsSuperclassOf(type: KClass<*>, child: KClass<*>) = indexedIsSubclassOf(child, type)

fun indexedSafeCast(type: KClass<*>, value: Any?) = value.takeIf(type::isInstance)

@Suppress("UNCHECKED_CAST")
fun indexedAnnotations(element: KAnnotatedElement): List<Annotation> = when (element) {
    is KClass<*> -> indexedClassValue(element, "annotations") as List<Annotation>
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
        val parameters = lookup.entry(classifier)?.details?.values?.get("typeParameters") as? List<*>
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
    if (element is KClass<*> && lookup.entry(element)?.details?.values?.containsKey("annotations") != true) {
        return element.findAnnotations(annotation)
    }
    return indexedAnnotations(element).filter { annotation.isInstance(it) } as List<A>
}
