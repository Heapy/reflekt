package io.heapy.reflekt.fallback

import io.heapy.reflekt.invocation.Arguments
import io.heapy.reflekt.model.ClassOperation
import io.heapy.reflekt.access.declarationOwner
import io.heapy.reflekt.invocation.isOmitted
import io.heapy.reflekt.platform.PlatformFallback
import java.util.Collections
import kotlin.coroutines.Continuation
import kotlin.coroutines.intrinsics.startCoroutineUninterceptedOrReturn
import kotlin.jvm.internal.ClassReference
import kotlin.reflect.*
import kotlin.reflect.full.*
import kotlin.reflect.jvm.isAccessible

public class FullFallback : PlatformFallback {
    override fun isSubtype(type: KType, other: KType): Boolean = type.isSubtypeOf(other)
    override fun createType(
        classifier: KClassifier, arguments: List<KTypeProjection>, nullable: Boolean, annotations: List<Annotation>,
    ): KType {
        val slots = TypeInput(arguments)
        val markers = TypeInput(annotations)
        val type = requireFull(classifier).createType(slots, nullable, markers)
        slots.freeze()
        markers.freeze()
        return type
    }

    // Full validates arity before reading any list elements and retains both lists. Snapshot
    // them after validation so a custom classifier's typeParameters getter only runs once.
    private class TypeInput<T>(private var values: List<T>) : java.util.AbstractList<T>() {
        override val size get() = values.size
        override fun get(index: Int): T = values[index]
        fun freeze() { values = values.toList() }
    }

    private fun KType.snapshot(): KType =
        requireNotNull(classifier).createType(arguments.freeze(), isMarkedNullable, annotations.freeze())

    private fun <T> List<T>.freeze(): List<T> = if (isEmpty()) emptyList() else Collections.unmodifiableList(ArrayList(this))

    override fun <A : Annotation> annotations(element: KAnnotatedElement, annotation: KClass<A>): List<A> =
        requireFull(element).findAnnotations(annotation)
    override fun accessible(reference: KCallable<*>): Boolean = reference.isAccessible
    override fun setAccessible(reference: KCallable<*>, value: Boolean) { reference.isAccessible = value }
    override suspend fun <R> callSuspend(reference: KCallable<R>, args: Array<out Any?>): R = reference.callSuspend(*args)
    override suspend fun <R> callSuspendBy(reference: KCallable<R>, args: Map<KParameter, Any?>): R =
        reference.callSuspendBy(args)

    override fun invokeInherited(reference: KFunction<*>, args: Arguments, completion: Continuation<Any?>?): Any? {
        requireFull(declarationOwner(reference))
        val supplied = HashMap<KParameter, Any?>()
        for (p in reference.parameters) if (!isOmitted(args[p.index])) supplied[p] = args[p.index]
        if (completion == null) return reference.callBy(supplied)
        val invoke: suspend () -> Any? = { reference.callSuspendBy(supplied) }
        return invoke.startCoroutineUninterceptedOrReturn(completion)
    }

    // A child provider cannot change the reflection backend selected by a parent-loaded stdlib.
    private fun <T> requireFull(value: T): T {
        if (value is ClassReference) throw KotlinReflectionNotSupportedError(
            "The class loader defining kotlin-stdlib must also see kotlin-reflect. Load both in the shared parent.",
        )
        return value
    }

    override fun classValue(type: KClass<*>, operation: ClassOperation): Any? = resolve(requireFull(type), operation)
    override fun annotationDefault(type: KClass<*>, name: String): Any =
        checkNotNull(requireFull(type).java.getDeclaredMethod(name).defaultValue)

    private fun resolve(type: KClass<*>, operation: ClassOperation): Any? = when (operation) {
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
        ClassOperation.STAR_PROJECTED_TYPE -> type.starProjectedType.let { if (it.arguments.isEmpty()) it else it.snapshot() }
        ClassOperation.SUPERTYPES -> type.supertypes
        ClassOperation.ALL_SUPERTYPES -> type.allSupertypes
        ClassOperation.SUPERCLASSES -> type.superclasses
        ClassOperation.ALL_SUPERCLASSES -> type.allSuperclasses
        ClassOperation.NESTED_CLASSES -> type.nestedClasses
        ClassOperation.SEALED_SUBCLASSES -> type.sealedSubclasses
        ClassOperation.COMPANION_OBJECT -> type.companionObject
        ClassOperation.COMPANION_OBJECT_INSTANCE -> type.companionObjectInstance
    }
}
