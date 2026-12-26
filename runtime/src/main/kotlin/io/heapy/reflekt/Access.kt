package io.heapy.reflekt

import io.heapy.reflekt.invocation.GeneratedFunction
import io.heapy.reflekt.metadata.ClassMetadata
import kotlin.reflect.*
import kotlin.reflect.jvm.isAccessible

/** Access grants belong to one result, never to the shared catalog. */
private class Grant {
    @Volatile var enabled = false

    fun check(function: GeneratedFunction) {
        if (!enabled && (function.visibility == KVisibility.PRIVATE || function.visibility == KVisibility.PROTECTED)) {
            throw IllegalAccessException("Cannot access ${function.name} without isAccessible")
        }
    }
}

private interface AccessControlled {
    val grant: Grant
}

private class CheckedFunction(
    private val target: GeneratedFunction, override val grant: Grant = Grant(),
) : KFunction<Any?> by target, AccessControlled {
    fun permitted(): GeneratedFunction = target.also(grant::check)
    override fun call(vararg args: Any?): Any? = permitted().call(*args)
    override fun callBy(args: Map<KParameter, Any?>): Any? = permitted().callBy(args)
}

private open class CheckedProperty(
    private val target: GeneratedFunction,
) : KProperty1<Any?, Any?>, KCallable<Any?> by target, AccessControlled {
    override val grant = Grant()
    val reader = CheckedFunction(target, grant)
    override val isConst get() = target.flags.isConst
    override val isLateinit get() = target.flags.isLateinit
    override fun invoke(receiver: Any?) = get(receiver)
    override fun get(receiver: Any?) = reader.call(receiver)
    override fun call(vararg args: Any?) = reader.call(*args)
    override fun callBy(args: Map<KParameter, Any?>) = reader.callBy(args)
    override val getter get() = indexedGetter1(this)
    override fun getDelegate(receiver: Any?): Any? {
        val read = target.delegate ?: return null
        if (!grant.enabled) throw IllegalAccessException("Enable isAccessible to read the delegate")
        return read(arrayOf(receiver))
    }
}

private class CheckedMutableProperty(read: GeneratedFunction, write: GeneratedFunction) :
    CheckedProperty(read), KMutableProperty1<Any?, Any?> {
    val writer = CheckedFunction(write, grant)
    override val setter get() = indexedSetter1(this)
    override fun set(receiver: Any?, value: Any?) { writer.call(receiver, value) }
}

internal fun ClassMetadata.expose(reference: KCallable<*>): KCallable<*> {
    val fn = functions[reference] ?: return reference
    val setter = setters[reference]
    if (fn.visibility == KVisibility.PUBLIC && fn.delegate == null &&
        (setter == null || setter.visibility == KVisibility.PUBLIC)) return reference
    return when {
        reference is KFunction<*> -> CheckedFunction(fn)
        setter != null -> CheckedMutableProperty(fn, setter)
        else -> CheckedProperty(fn)
    }
}

internal fun checkedInvocation(reference: KCallable<*>) = (reference as? CheckedFunction)?.permitted()
internal fun hasAccessGrant(reference: KCallable<*>) = reference is AccessControlled

internal fun checkedAccessor(reference: KCallable<*>, setter: Boolean): KFunction<Any?>? =
    if (setter) (reference as? CheckedMutableProperty)?.writer else (reference as? CheckedProperty)?.reader

fun indexedAccessible(reference: KCallable<*>): Boolean =
    if (reference is AccessControlled) reference.grant.enabled else reference.isAccessible

fun setIndexedAccessible(reference: KCallable<*>, value: Boolean) {
    if (reference is AccessControlled) reference.grant.enabled = value else reference.isAccessible = value
}
