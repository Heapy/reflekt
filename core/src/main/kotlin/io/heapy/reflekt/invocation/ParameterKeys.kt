package io.heapy.reflekt.invocation

import io.heapy.reflekt.model.*
import java.lang.annotation.IncompleteAnnotationException
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Modifier
import kotlin.jvm.internal.CallableReference
import kotlin.jvm.internal.TypeReference
import kotlin.reflect.*

// Full accepts only its own parameter implementation. Keep the public keys
// separate from the binder's JVM slots and restrict their lifetime to the handle.
internal object ParameterKeys {
    fun of(handle: KCallable<*>?, slots: List<KParameter>, bits: Int): List<KParameter> {
        val setter = bits and FUNCTION_SETTER != 0
        // Full 2.5 cannot read the value annotations for a field-only private setter.
        if (setter && bits and FUNCTION_VISIBILITY_MASK == FUNCTION_PRIVATE && bits and FUNCTION_SETTER_METHOD == 0) {
            return slots
        }
        return mirrorKeys(handle, slots, setter, getter = false) ?: slots
    }

    @JvmStatic fun getter(property: KProperty<*>, slots: List<KParameter>): List<KParameter> {
        if (fullReferences) mirrorKeys(property, slots, setter = false, getter = true)?.let { return it }
        return parameterKeys(slots, CallableReference.NO_RECEIVER, -1, false)
    }

    private fun mirrorKeys(
        handle: KCallable<*>?, slots: List<KParameter>, setter: Boolean, getter: Boolean,
    ): List<KParameter>? {
        if (slots.isEmpty() || handle !is CallableReference) return null
        try {
            val mirror: KCallable<*> = handle.compute()
            if (mirror === handle) return null
            val keys = when {
                setter -> (mirror as KMutableProperty<*>).setter.parameters
                getter -> (mirror as KProperty<*>).getter.parameters
                else -> mirror.parameters
            }
            if (keys.size != slots.size) return null
            for (i in slots.indices) if (!slots[i].compatible(keys[i])) return null
            return buildList(keys.size) { addAll(keys) }
        } catch (_: UninitializedPropertyAccessException) {
            // Full 2.5 computes forward and recursive array bounds before it installs them.
            return null
        }
    }

    private fun KParameter.compatible(key: KParameter): Boolean {
        if (index != key.index || kind != key.kind) return false
        val slot = if (this is ViewParameter) original else this
        if (slot !is ParameterMetadata) return true
        // Full may not open a private repeatable container. Never force that
        // reader or a deferred indexed reader just to select a parameter key.
        val annotations = slot.metadata ?: return false
        if (annotations is DeferredAnnotations) return false
        if (annotations.isNotEmpty()) {
            for (note in annotations) if (!Modifier.isPublic(note.annotationClass.java.modifiers)) return false
            if (!annotations.match(key)) return false
        }
        val token = slot.token
        // Raw Java relays can lose the component class or its nullability in Full.
        return token is TypeReference || (token.classifier as? KClass<*>)?.java?.isArray != true || token == key.type
    }

    // A removed default must fail only on element access. Full 2.4 can also
    // open a private repeatable container elsewhere on the declaring class.
    private fun List<Annotation>.match(key: KParameter): Boolean = try {
        this == key.annotations
    } catch (_: IncompleteAnnotationException) {
        false
    } catch (failure: InvocationTargetException) {
        when (failure.targetException) {
            is IncompleteAnnotationException, is IllegalAccessError -> false
            else -> throw failure
        }
    }
}
