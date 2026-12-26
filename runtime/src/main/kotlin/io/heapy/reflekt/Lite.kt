@file:Suppress("UNCHECKED_CAST")

package io.heapy.reflekt

import io.heapy.reflekt.index.TypeEntry
import io.heapy.reflekt.access.*
import io.heapy.reflekt.resolution.uniqueNames
import io.heapy.reflekt.invocation.IndexedInvoker
import java.util.concurrent.ConcurrentHashMap
import kotlin.reflect.*
import kotlin.jvm.internal.CallableReference
import kotlin.jvm.internal.Reflection
import kotlinx.reflect.lite.KPackage as LitePackage
import kotlinx.reflect.lite.jvm.kotlinPackage as originalPackage
import kotlinx.reflect.lite.jvm.kotlinFunction as originalFunction
import kotlinx.reflect.lite.jvm.kotlinProperty as originalProperty
import kotlinx.reflect.lite.KClass as LiteClass
import kotlinx.reflect.lite.KCallable as LiteCallable
import kotlinx.reflect.lite.KFunction as LiteFunction
import kotlinx.reflect.lite.KParameter as LiteParameter
import kotlinx.reflect.lite.KProperty1 as LiteProperty
import kotlinx.reflect.lite.KMutableProperty1 as LiteMutable
import kotlinx.reflect.lite.KType as LiteType
import kotlinx.reflect.lite.KTypeParameter as LiteTypeParameter
import kotlinx.reflect.lite.KVariance as LiteVariance
import kotlinx.reflect.lite.KVisibility as LiteVisibility
import kotlinx.reflect.lite.full.callSuspend as originalSuspend
import kotlinx.reflect.lite.full.primaryConstructor as originalPrimary
import kotlinx.reflect.lite.full.isAccessible as originalAccessible
import kotlinx.reflect.lite.jvm.kotlin as originalClass
import kotlinx.reflect.lite.jvm.java as originalJava
import kotlinx.reflect.lite.jvm.javaConstructor as originalConstructor
import kotlinx.reflect.lite.jvm.javaMethod as originalMethod
import kotlinx.reflect.lite.jvm.javaField as originalField
import kotlinx.reflect.lite.jvm.javaGetter as originalGetter
import kotlinx.reflect.lite.jvm.javaSetter as originalSetter
import kotlinx.reflect.lite.jvm.javaType as originalType
import kotlinx.reflect.lite.jvm.companionObject as originalCompanion

// The optional dependency stays in this file. Ordinary Reflekt consumers never load its types.
private val classes = ConcurrentHashMap<Class<*>, IndexedClass<*>>()

fun <T : Any> liteClass(type: Class<T>): LiteClass<T> {
    classes[type]?.let { return it as LiteClass<T> }
    val source = type.kotlin
    val entry = lookup.entry(source) ?: return type.originalClass
    val result = IndexedClass(source, entry)
    return classes.putIfAbsent(type, result) as? LiteClass<T> ?: result
}

fun <T : Any> litePackage(type: Class<T>): LitePackage<T> {
    val functions = catalog.facades[Reflection.getOrCreateKotlinPackage(type)] ?: return type.originalPackage
    return object : LitePackage<T> {
        override val members get() = functions.map { FunctionAdapter(it, type) }
    }
}

fun litePropertyFromField(field: java.lang.reflect.Field): kotlinx.reflect.lite.KProperty<*>? {
    if (field.isSynthetic) return null
    if (lookup.entry(field.declaringClass.kotlin) == null) return field.originalProperty
    return liteClass(field.declaringClass).members.filterIsInstance<kotlinx.reflect.lite.KProperty<*>>()
        .firstOrNull { it.name == field.name } ?: field.originalProperty
}

fun liteFunctionFromMethod(method: java.lang.reflect.Method): LiteFunction<*>? {
    val owner = method.declaringClass
    if (java.lang.reflect.Modifier.isStatic(method.modifiers)) {
        if (Reflection.getOrCreateKotlinPackage(owner) !in catalog.facades) return method.originalFunction
        return litePackage(owner).members.filterIsInstance<LiteFunction<*>>().singleOrNull { it.name == method.name }
            ?: method.originalFunction
    }
    if (lookup.entry(owner.kotlin) == null) return method.originalFunction
    return liteClass(owner).members.filterIsInstance<LiteFunction<*>>().singleOrNull { it.name == method.name }
        ?: method.originalFunction
}

fun <T : Any> liteFunctionFromConstructor(ctor: java.lang.reflect.Constructor<T>): LiteFunction<T>? {
    if (lookup.entry(ctor.declaringClass.kotlin) == null) return ctor.originalFunction
    val signature = "<init>" + java.lang.invoke.MethodType.methodType(Void.TYPE, ctor.parameterTypes.toList())
        .toMethodDescriptorString()
    return liteClass(ctor.declaringClass).constructors.firstOrNull {
        ((it as? FunctionAdapter<*>)?.original as? CallableReference)?.signature == signature
    } ?: ctor.originalFunction
}

fun <T> liteJava(type: LiteClass<T>): Class<T> =
    if (type is IndexedClass<*>) type.source.java as Class<T> else type.originalJava

fun <T : Any> litePrimary(type: LiteClass<T>): LiteFunction<T>? =
    if (type is IndexedClass<T>) type.primary else type.originalPrimary

fun liteCompanion(type: kotlinx.reflect.lite.KDeclarationContainer): LiteClass<*>? =
    if (type is IndexedClass<*>) type.nestedClasses.firstOrNull { it.isCompanion } else type.originalCompanion

fun liteSingleMember(type: LiteClass<*>, name: String): LiteCallable<*> {
    if (type is IndexedClass<*>) type.byName[name]?.let { return it }
    return type.members.single { it.name == name }
}

suspend fun <R> liteCallSuspend(value: LiteCallable<R>, vararg args: Any?): R =
    if (value is CallableAdapter<R>) indexedCallSuspend(value.original, *args) else value.originalSuspend(*args)

fun liteAccessible(value: LiteCallable<*>): Boolean =
    if (value is CallableAdapter<*>) value.accessible else value.originalAccessible

fun setLiteAccessible(value: LiteCallable<*>, enabled: Boolean) {
    if (value is CallableAdapter<*>) value.accessible = enabled else value.originalAccessible = enabled
}

private data class IndexedClass<T : Any>(val source: KClass<T>, private val entry: TypeEntry) : LiteClass<T> {
    private val details get() = entry.details
    @Volatile private var publicConstructors: List<LiteFunction<T>>? = null
    @Volatile private var publicMembers: List<LiteCallable<*>>? = null
    val byName by lazy {
        uniqueNames(members, { it.name }) { member ->
            member.takeIf { it is CallableAdapter<*> && !hasAccessGrant(it.original) }
        }
    }
    private val native get() = source.java.originalClass
    override val simpleName get() = source.simpleName
    override val qualifiedName get() = source.qualifiedName
    override val visibility get() = LiteVisibility.PUBLIC
    override val isFinal get() = entry.has(ClassModifiers.FINAL)
    override val isOpen get() = entry.has(ClassModifiers.OPEN)
    override val isAbstract get() = entry.has(ClassModifiers.ABSTRACT)
    override val isSealed get() = entry.has(ClassModifiers.SEALED)
    override val isData get() = entry.has(ClassModifiers.DATA)
    override val isInner get() = entry.has(ClassModifiers.INNER)
    override val isCompanion get() = entry.has(ClassModifiers.COMPANION)
    override val isFun get() = entry.has(ClassModifiers.FUN)
    override val isValue get() = entry.has(ClassModifiers.VALUE)
    override val typeParameters get() = details.typeParameters
        ?.map(::TypeParameterAdapter) ?: native.typeParameters
    override val supertypes get() = details.supertypes?.map(::TypeAdapter) ?: native.supertypes
    override val nestedClasses get() = details.nestedClasses
        ?.map { liteClass(it.java) } ?: native.nestedClasses
    override val sealedSubclasses get() = details.sealedSubclasses?.let { it as List<KClass<T>> }
        ?.map { liteClass(it.java) } ?: native.sealedSubclasses
    val primary: LiteFunction<T>? get() {
        if (!entry.constructorDetails.completeness.primary) return native.originalPrimary
        val ctor = indexedClassValue(source, ClassOperation.PRIMARY_CONSTRUCTOR) as KFunction<T>? ?: return null
        return FunctionAdapter(ctor)
    }
    override val constructors: Collection<LiteFunction<T>> get() {
        publicConstructors?.let { return it }
        if (!entry.constructorDetails.completeness.constructors) return native.constructors
        val references = indexedConstructors(source)
        val result = buildList { for (ref in references) add(FunctionAdapter(ref)) }
        if (references.none(::hasAccessGrant)) publicConstructors = result
        return result
    }

    override val members: Collection<LiteCallable<*>> get() {
        publicMembers?.let { return it }
        if (!details.completeness.members) return native.members
        val references = indexedClassValue(source, ClassOperation.MEMBERS) as Collection<KCallable<*>>
        val result = buildList<LiteCallable<*>> {
            for (ref in references) add(when (ref) {
                is KFunction<*> -> FunctionAdapter(ref)
                is KMutableProperty1<*, *> -> MutableAdapter(ref as KMutableProperty1<Any?, Any?>)
                is KProperty1<*, *> -> PropertyAdapter(ref as KProperty1<Any?, Any?>)
                else -> return native.members
            })
        }
        if (references.none(::hasAccessGrant)) publicMembers = result
        return result
    }
}

private data class TypeAdapter(val source: KType) : LiteType {
    override val classifier get() = when (val type = source.classifier) {
        is KClass<*> -> liteClass(type.java)
        is KTypeParameter -> TypeParameterAdapter(type)
        else -> null
    }
    override val arguments get() = source.arguments.map {
        kotlinx.reflect.lite.KTypeProjection(it.variance?.let { v -> LiteVariance.valueOf(v.name) }, it.type?.let(::TypeAdapter))
    }
    override val isMarkedNullable get() = source.isMarkedNullable
}

private data class TypeParameterAdapter(val source: KTypeParameter) : LiteTypeParameter {
    override val name get() = source.name
    override val variance get() = LiteVariance.valueOf(source.variance.name)
    override val upperBounds get() = source.upperBounds.map(::TypeAdapter)
    override val isReified get() = source.isReified
}

private data class ParameterAdapter(val source: KParameter) : LiteParameter {
    override val index get() = source.index
    override val name get() = source.name
    override val kind get() = LiteParameter.Kind.valueOf(source.kind.name)
    override val isOptional get() = source.isOptional
    override val isVararg get() = source.isVararg
    override val type get() = TypeAdapter(source.type)
}

private abstract class CallableAdapter<R>(val original: KCallable<R>) : LiteCallable<R> {
    protected val target = indexedCallable(original)
    // Public adapters need no grant to invoke, but Lite exposes a mutable flag on each handle.
    @Volatile var accessible = false
        get() = if (hasAccessGrant(original)) indexedAccessible(original) else field
        set(value) {
            if (hasAccessGrant(original)) setIndexedAccessible(original, value) else field = value
        }
    override val name get() = original.name
    override val visibility get() = target.visibility?.let { LiteVisibility.valueOf(it.name) }
    override val parameters: List<LiteParameter> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        buildList { for (parameter in target.parameters) add(ParameterAdapter(parameter)) }
    }
    override val typeParameters get() = target.typeParameters.map(::TypeParameterAdapter)
    override val returnType get() = TypeAdapter(target.returnType)
    override val isFinal get() = target.isFinal
    override val isOpen get() = target.isOpen
    override val isAbstract get() = target.isAbstract
    override val isSuspend get() = target.isSuspend
    override fun call(vararg args: Any?): R = target.call(*args)
    override fun callBy(args: Map<LiteParameter, Any?>): R {
        if (target is IndexedInvoker) return target.dispatchBy(args, parameters, null) as R
        return target.callBy(args.mapKeys { (parameter, _) -> (parameter as ParameterAdapter).source })
    }
    override fun equals(other: Any?) = other is CallableAdapter<*> && original == other.original
    override fun hashCode() = original.hashCode()
}

private open class FunctionAdapter<R>(source: KFunction<R>, val facade: Class<*>? = null) : CallableAdapter<R>(source), LiteFunction<R> {
    private val fn = target as KFunction<R>
    override val isInline get() = fn.isInline
    override val isInfix get() = fn.isInfix
    override val isOperator get() = fn.isOperator
    override val isExternal get() = fn.isExternal
    override val isSuspend get() = fn.isSuspend
}

private open class PropertyAdapter(private val read: KProperty1<Any?, Any?>) :
    CallableAdapter<Any?>(read), LiteProperty<Any?, Any?> {
    override val isConst get() = indexedIsConst(read)
    override val isLateInit get() = indexedIsLateinit(read)
    override fun get(receiver: Any?) = read.get(receiver)
    override fun invoke(receiver: Any?) = get(receiver)
    override val getter: LiteProperty.Getter<Any?, Any?> get() =
        object : FunctionAdapter<Any?>(indexedGetter1(read)), LiteProperty.Getter<Any?, Any?> {
            override val property get() = this@PropertyAdapter
            override fun invoke(receiver: Any?) = read.get(receiver)
        }
}

private class MutableAdapter(private val write: KMutableProperty1<Any?, Any?>) :
    PropertyAdapter(write), LiteMutable<Any?, Any?> {
    override fun set(receiver: Any?, value: Any?) = write.set(receiver, value)
    override val setter: LiteMutable.Setter<Any?, Any?> get() =
        object : FunctionAdapter<Unit>(indexedSetter1(write)), LiteMutable.Setter<Any?, Any?> {
            override val property get() = this@MutableAdapter
            override fun invoke(receiver: Any?, value: Any?) = write.set(receiver, value)
        }
}

// Lite's JVM extensions cast to its private implementations. Resolve their native counterpart only on demand.
private fun LiteCallable<*>.nativeCallable(): LiteCallable<*>? {
    if (this !is CallableAdapter<*>) return this
    val facade = (this as? FunctionAdapter<*>)?.facade
    val type = (indexedCallable(original).container as? KClass<*>)?.java?.originalClass
    val container = type ?: facade?.originalPackage ?: return null
    val candidates = if (name == "<init>") type?.constructors ?: return null else container.members.filter {
        it.name == name && (it is LiteFunction<*>) == (this is LiteFunction<*>)
    }
    if (candidates.size <= 1) return candidates.singleOrNull()
    val signature = parameters.map { (it.type.classifier as? LiteClass<*>)?.qualifiedName }
    return candidates.singleOrNull { candidate ->
        candidate.parameters.map { (it.type.classifier as? LiteClass<*>)?.qualifiedName } == signature
    }
}

fun <T> liteJavaConstructor(value: LiteFunction<T>) =
    (value.nativeCallable() as? LiteFunction<T>)?.originalConstructor

fun liteJavaMethod(value: LiteFunction<*>) = when (value) {
    is kotlinx.reflect.lite.KProperty.Getter<*> -> liteJavaGetter(value.property)
    is kotlinx.reflect.lite.KMutableProperty.Setter<*> -> liteJavaSetter(value.property as kotlinx.reflect.lite.KMutableProperty<*>)
    else -> (value.nativeCallable() as? LiteFunction<*>)?.originalMethod
}

fun liteJavaField(value: kotlinx.reflect.lite.KProperty<*>) =
    (value.nativeCallable() as? kotlinx.reflect.lite.KProperty<*>)?.originalField

fun liteJavaGetter(value: kotlinx.reflect.lite.KProperty<*>) =
    (value.nativeCallable() as? kotlinx.reflect.lite.KProperty<*>)?.originalGetter

fun liteJavaSetter(value: kotlinx.reflect.lite.KMutableProperty<*>) =
    (value.nativeCallable() as? kotlinx.reflect.lite.KMutableProperty<*>)?.originalSetter

@OptIn(ExperimentalStdlibApi::class)
fun liteJavaType(value: LiteType) = if (value is TypeAdapter) value.source.javaType else value.originalType
