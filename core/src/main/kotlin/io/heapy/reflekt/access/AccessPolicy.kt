package io.heapy.reflekt.access

import io.heapy.reflekt.indexedGetter1
import io.heapy.reflekt.ProtectedEnumMethod
import io.heapy.reflekt.indexedSetter1
import io.heapy.reflekt.invocation.GeneratedFunction
import io.heapy.reflekt.metadata.ClassMetadata
import kotlin.reflect.*
import kotlin.jvm.internal.CallableReference

/** Access grants belong to one result, never to the shared catalog. */
internal class AccessGrant(private val inherited: ProtectedEnumMethod? = null) {
    @Volatile var enabled = false
        set(value) {
            if (value) inherited?.checkAccess()
            field = value
        }

    fun check(function: GeneratedFunction) {
        if (!enabled && (function.visibility == KVisibility.PRIVATE || function.visibility == KVisibility.PROTECTED)) {
            throw IllegalAccessException("Cannot access ${function.name} without isAccessible")
        }
    }
}

private interface AccessControlled {
    val grant: AccessGrant
    val identity: KCallable<*>

    fun sameDeclaration(other: Any?): Boolean = when (other) {
        is AccessControlled -> identity == other.identity
        is kotlin.jvm.internal.CallableReference -> identity == other
        else -> false
    }
}

private class CheckedFunction(
    private val target: GeneratedFunction, override val grant: AccessGrant = AccessGrant(target.reference as? ProtectedEnumMethod),
) : KFunction<Any?> by target, AccessControlled {
    override val identity get() = target.reference
    override fun equals(other: Any?) = sameDeclaration(other)
    override fun hashCode() = identity.hashCode()
    fun permitted(): GeneratedFunction = target.also(grant::check)
    override fun call(vararg args: Any?): Any? = permitted().call(*args)
    override fun callBy(args: Map<KParameter, Any?>): Any? = permitted().callBy(args)
}

private open class CheckedProperty(
    private val target: GeneratedFunction,
) : KProperty1<Any?, Any?>, KCallable<Any?> by target, AccessControlled {
    override val identity get() = target.reference
    override fun equals(other: Any?) = sameDeclaration(other)
    override fun hashCode() = identity.hashCode()
    override val grant = AccessGrant()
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

/** Read the owner without calling KCallable.container, which was added to stdlib in Kotlin 2.5. */
public fun declarationOwner(callable: KCallable<*>): KClass<*>? {
    val reference = (callable as? AccessControlled)?.identity ?: callable
    return (reference as? CallableReference)?.owner as? KClass<*>
}

internal fun ClassMetadata.requiresGrant(fn: GeneratedFunction): Boolean =
    fn.visibility != KVisibility.PUBLIC || fn.delegate != null ||
        setters[fn.reference]?.visibility?.let { it != KVisibility.PUBLIC } == true

internal fun ClassMetadata.expose(reference: KCallable<*>): KCallable<*> {
    val fn = functions[reference] ?: return reference
    if (!requiresGrant(fn)) return reference
    val setter = setters[reference]
    return when {
        reference is KFunction<*> -> CheckedFunction(fn)
        setter != null -> CheckedMutableProperty(fn, setter)
        else -> CheckedProperty(fn)
    }
}

internal fun checkedInvocation(reference: KCallable<*>) = (reference as? CheckedFunction)?.permitted()
public fun hasAccessGrant(reference: KCallable<*>): Boolean = reference is AccessControlled

internal fun checkedAccessor(reference: KCallable<*>, setter: Boolean): KFunction<Any?>? =
    if (setter) (reference as? CheckedMutableProperty)?.writer else (reference as? CheckedProperty)?.reader

internal fun KCallable<*>.grant(): AccessGrant? = (this as? AccessControlled)?.grant
