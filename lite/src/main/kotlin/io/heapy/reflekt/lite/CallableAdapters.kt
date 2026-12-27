@file:Suppress("NO_REFLECTION_IN_CLASS_PATH", "UNCHECKED_CAST")

package io.heapy.reflekt.lite

import io.heapy.reflekt.invocation.IndexedInvoker
import io.heapy.reflekt.resolution.indexedAccessible
import io.heapy.reflekt.resolution.indexedCallable
import io.heapy.reflekt.resolution.indexedGetter1
import io.heapy.reflekt.resolution.indexedIsConst
import io.heapy.reflekt.resolution.indexedIsLateinit
import io.heapy.reflekt.resolution.indexedSetter1
import io.heapy.reflekt.resolution.setIndexedAccessible
import io.heapy.reflekt.runtime.*
import kotlin.jvm.internal.TypeReference
import kotlin.reflect.*
import kotlinx.reflect.lite.KCallable as LiteCallable
import kotlinx.reflect.lite.KFunction as LiteFunction
import kotlinx.reflect.lite.KMutableProperty1 as LiteMutable
import kotlinx.reflect.lite.KParameter as LiteParameter
import kotlinx.reflect.lite.KProperty1 as LiteProperty
import kotlinx.reflect.lite.KVisibility as LiteVisibility

internal abstract class CallableAdapter<R>(val original: KCallable<R>) : LiteCallable<R> {
    protected val target = indexedCallable(original)
    var accessible: Boolean
        get() = indexedAccessible(original)
        set(value) = setIndexedAccessible(original, value)
    override val name get() = original.name
    override val visibility get() = target.visibility?.let { LiteVisibility.valueOf(it.name) }
    // Neither the callable nor the projected types are safe publication monitors. Clients own both.
    private val publication = Any()
    @Volatile private var inputs: List<ParameterAdapter>? = null
    override val parameters: List<ParameterAdapter> get() = inputs ?: loadParameters()

    private fun loadParameters(): List<ParameterAdapter> {
        val source = target.parameters
        val view = buildList(source.size) { for (parameter in source) add(ParameterAdapter(parameter)) }
        return synchronized(publication) { inputs ?: view.also { inputs = it } }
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
    override fun call(vararg args: Any?): R = target.call(*args)
    override fun callBy(args: Map<LiteParameter, Any?>): R {
        require(!isSuspend) { "Use callSuspend for $name" }
        // Lite reads defaults from the declaration itself, unlike Full on an explicit override.
        for (i in parameters.indices) {
            val parameter = parameters[i]
            if (parameter.overrideDefault) require(parameter in args)
        }
        if (target is IndexedInvoker) return target.dispatchBy(args, parameters, null) as R
        return target.callBy(args.mapKeys { (parameter, _) -> (parameter as ParameterAdapter).source })
    }
    override fun equals(other: Any?) = other is CallableAdapter<*> && original == other.original
    override fun hashCode() = original.hashCode()
}

internal open class FunctionAdapter<R>(source: KFunction<R>, val facade: Class<*>? = null) : CallableAdapter<R>(source), LiteFunction<R> {
    private val fn = target as KFunction<R>
    override val isInline get() = fn.isInline
    override val isInfix get() = fn.isInfix
    override val isOperator get() = fn.isOperator
    override val isExternal get() = fn.isExternal
    override val isSuspend get() = fn.isSuspend
}

internal open class PropertyAdapter(private val read: KProperty1<Any?, Any?>) :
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

internal class MutableAdapter(private val write: KMutableProperty1<Any?, Any?>) :
    PropertyAdapter(write), LiteMutable<Any?, Any?> {
    override fun set(receiver: Any?, value: Any?) = write.set(receiver, value)
    override val setter: LiteMutable.Setter<Any?, Any?> get() =
        object : FunctionAdapter<Unit>(indexedSetter1(write)), LiteMutable.Setter<Any?, Any?> {
            override val property get() = this@MutableAdapter
            override fun invoke(receiver: Any?, value: Any?) = write.set(receiver, value)
        }
}
