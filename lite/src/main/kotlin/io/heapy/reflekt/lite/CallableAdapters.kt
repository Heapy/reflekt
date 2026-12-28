@file:Suppress("NO_REFLECTION_IN_CLASS_PATH", "UNCHECKED_CAST")

package io.heapy.reflekt.lite

import io.heapy.reflekt.invocation.IndexedInvoker
import io.heapy.reflekt.invocation.sharedReadFailure
import io.heapy.reflekt.invocation.sharedReader
import io.heapy.reflekt.resolution.indexedAccessible
import io.heapy.reflekt.resolution.indexedCallable
import io.heapy.reflekt.resolution.indexedGetter1
import io.heapy.reflekt.resolution.indexedGetter2
import io.heapy.reflekt.resolution.indexedIsConst
import io.heapy.reflekt.resolution.indexedIsLateinit
import io.heapy.reflekt.resolution.indexedSetter1
import io.heapy.reflekt.resolution.indexedSetter2
import io.heapy.reflekt.resolution.setIndexedAccessible
import io.heapy.reflekt.runtime.*
import kotlin.jvm.internal.TypeReference
import kotlin.reflect.*
import kotlinx.reflect.lite.KCallable as LiteCallable
import kotlinx.reflect.lite.KFunction as LiteFunction
import kotlinx.reflect.lite.KMutableProperty1 as LiteMutable
import kotlinx.reflect.lite.KMutableProperty2 as LiteExtensionMutable
import kotlinx.reflect.lite.KParameter as LiteParameter
import kotlinx.reflect.lite.KProperty1 as LiteProperty
import kotlinx.reflect.lite.KProperty2 as LiteExtension
import kotlinx.reflect.lite.KVisibility as LiteVisibility

internal abstract class CallableAdapter<R>(val original: KCallable<R>) : LiteCallable<R> {
    // Lite shares callBy keys between a property and its getter. Full distinguishes the two.
    protected val target: KCallable<R> = (original as? KProperty.Getter<*>)?.let {
        indexedCallable(it.property) as? KFunction<R>
    } ?: indexedCallable(original)
    var accessible: Boolean
        get() = indexedAccessible(original)
        set(value) = setIndexedAccessible(original, value)
    override val name get() = original.name
    override val visibility get() = target.visibility?.let { LiteVisibility.valueOf(it.name) }
    // Neither the callable nor the projected types are safe publication monitors. Clients own both.
    private val publication = Any()
    // The volatile parameter list publishes the matching invocation plan with its keys.
    private var namedTarget: IndexedInvoker? = null
    @Volatile private var inputs: List<ParameterAdapter>? = null
    override val parameters: List<ParameterAdapter> get() = inputs ?: loadParameters()

    @OptIn(ExperimentalContextParameters::class)
    private fun loadParameters(): List<ParameterAdapter> {
        val source = target.parameters
        // Lite exposes no context kind. JVM positional calls still consume the hidden slots.
        val view = buildList(source.size) {
            for (parameter in source) {
                if (parameter.kind != KParameter.Kind.CONTEXT) add(ParameterAdapter(size, parameter))
            }
        }
        return synchronized(publication) {
            inputs ?: view.also {
                if (target is IndexedInvoker && source.size == view.size) namedTarget = target
                inputs = it
            }
        }
    }

    override val typeParameters get() = target.typeParameters.map(::TypeParameterAdapter)
    @Volatile private var result: TypeAdapter? = null
    override val returnType: TypeAdapter get() {
        val type = target.returnType
        val current = result
        if (current?.source === type) return current
        if (target !is IndexedInvoker || type !is TypeReference) return TypeAdapter(type)
        return synchronized(publication) {
            result?.takeIf { it.source === type } ?: SignatureType(type, publication).also { result = it }
        }
    }
    override val isFinal get() = target.isFinal
    override val isOpen get() = target.isOpen
    override val isAbstract get() = target.isAbstract
    override val isSuspend get() = target.isSuspend
    override fun call(vararg args: Any?): R =
        if (target is IndexedInvoker) target.dispatch(args, null) as R else target.call(*args)
    override fun callBy(args: Map<LiteParameter, Any?>): R {
        require(!isSuspend) { "Use callSuspend for $name" }
        val keys = parameters
        val invoker = namedTarget
        if (invoker != null) return invoker.dispatchBy(args, keys, null, useOverrideDefaults = false) as R
        return callExternal(args, keys)
    }

    private fun callExternal(args: Map<LiteParameter, Any?>, keys: List<ParameterAdapter>): R {
        require(keys.size == target.parameters.size) { "Context arguments cannot be supplied by name in Lite" }
        return target.callBy(args.mapKeys { (parameter, _) -> (parameter as ParameterAdapter).source })
    }
    override fun equals(other: Any?) = other is CallableAdapter<*> && original == other.original
    override fun hashCode() = original.hashCode()
}

internal open class FunctionAdapter<R>(source: KFunction<R>, val facade: Class<*>? = null) : CallableAdapter<R>(source), LiteFunction<R> {
    private val fn get() = target as KFunction<R>
    override val isInline get() = fn.isInline
    override val isInfix get() = fn.isInfix
    override val isOperator get() = fn.isOperator
    override val isExternal get() = fn.isExternal
}

internal abstract class PropertyBase(read: KProperty<*>) :
    CallableAdapter<Any?>(read), kotlinx.reflect.lite.KProperty<Any?> {
    private val property get() = original as KProperty<*>
    override val isConst get() = indexedIsConst(property)
    override val isLateInit get() = indexedIsLateinit(property)
    protected val reader get() = when (val read = property) {
        is KProperty1<*, *> -> indexedGetter1(read)
        is KProperty2<*, *, *> -> indexedGetter2(read)
        else -> read.getter
    }
    protected val writer get() = when (val read = property) {
        is KMutableProperty1<*, *> -> indexedSetter1(read)
        is KMutableProperty2<*, *, *> -> indexedSetter2(read)
        else -> (read as KMutableProperty<*>).setter
    }
}

internal open class PropertyAdapter(read: KProperty<*>) :
    PropertyBase(read), LiteProperty<Any?, Any?> {
    private val direct = sharedReader(read)
    override fun get(receiver: Any?): Any? {
        val read = direct ?: return fallback(receiver)
        try {
            return read(receiver)
        } catch (failure: Throwable) {
            throw sharedReadFailure(original, receiver, failure)
        }
    }

    private fun fallback(receiver: Any?): Any? {
        val property = original as? KProperty1<Any?, *> ?: return call(receiver)
        return property.get(receiver)
    }

    override fun invoke(receiver: Any?) = get(receiver)
    override val getter: LiteProperty.Getter<Any?, Any?> get() =
        object : FunctionAdapter<Any?>(reader), LiteProperty.Getter<Any?, Any?> {
            override val property get() = this@PropertyAdapter
            override fun invoke(receiver: Any?) = get(receiver)
        }
}

internal class MutableAdapter(private val write: KMutableProperty<*>) :
    PropertyAdapter(write), LiteMutable<Any?, Any?> {
    override fun set(receiver: Any?, value: Any?) {
        if (write is KMutableProperty1<*, *>) (write as KMutableProperty1<Any?, Any?>).set(receiver, value)
        else writer.call(receiver, value)
    }
    override val setter: LiteMutable.Setter<Any?, Any?> get() =
        object : FunctionAdapter<Unit>(writer), LiteMutable.Setter<Any?, Any?> {
            override val property get() = this@MutableAdapter
            override fun invoke(receiver: Any?, value: Any?) = set(receiver, value)
        }
}

internal open class ExtensionAdapter(read: KProperty<*>) :
    PropertyBase(read), LiteExtension<Any?, Any?, Any?> {
    override fun get(receiver1: Any?, receiver2: Any?) = call(receiver1, receiver2)
    override fun invoke(receiver1: Any?, receiver2: Any?) = get(receiver1, receiver2)
    override val getter: LiteExtension.Getter<Any?, Any?, Any?> get() =
        object : FunctionAdapter<Any?>(reader), LiteExtension.Getter<Any?, Any?, Any?> {
            override val property get() = this@ExtensionAdapter
            override fun invoke(receiver1: Any?, receiver2: Any?) = get(receiver1, receiver2)
        }
}

internal class MutableExtensionAdapter(write: KMutableProperty<*>) :
    ExtensionAdapter(write), LiteExtensionMutable<Any?, Any?, Any?> {
    override fun set(receiver1: Any?, receiver2: Any?, value: Any?) { writer.call(receiver1, receiver2, value) }
    override val setter: LiteExtensionMutable.Setter<Any?, Any?, Any?> get() =
        object : FunctionAdapter<Unit>(writer), LiteExtensionMutable.Setter<Any?, Any?, Any?> {
            override val property get() = this@MutableExtensionAdapter
            override fun invoke(receiver1: Any?, receiver2: Any?, value: Any?) = set(receiver1, receiver2, value)
        }
}
