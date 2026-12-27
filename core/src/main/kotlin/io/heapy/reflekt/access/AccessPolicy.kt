package io.heapy.reflekt.access

import io.heapy.reflekt.FunctionModifiers as Flag
import io.heapy.reflekt.indexedGetter1
import io.heapy.reflekt.ProtectedEnumMethod
import io.heapy.reflekt.indexedSetter1
import io.heapy.reflekt.invocation.BoundFunction
import io.heapy.reflekt.invocation.GeneratedFunction
import io.heapy.reflekt.metadata.ClassMetadata
import kotlin.reflect.*
import kotlin.jvm.internal.CallableReference

/** Access grants belong to one result, never to the shared catalog. */
internal class AccessGrant(private val inherited: ProtectedEnumMethod? = null, modifiers: Int = 0) {
    private val shape = if (modifiers and Flag.ACCESS_MASK == 0) Flag.FIELD else modifiers and Flag.ACCESS_MASK
    @Volatile private var enabled = 0

    // Full and Lite update a backing field alongside the selected getter or setter method.
    private fun mask(handle: KCallable<*>) = shape and when (handle) {
        is KProperty.Getter<*> -> Flag.FIELD or Flag.GETTER_METHOD
        is KMutableProperty.Setter<*> -> Flag.FIELD or Flag.SETTER_METHOD
        else -> Flag.ACCESS_MASK
    }

    operator fun get(handle: KCallable<*>): Boolean {
        val required = mask(handle)
        return enabled and required == required
    }

    @Synchronized operator fun set(handle: KCallable<*>, value: Boolean) {
        if (value) inherited?.checkAccess()
        val required = mask(handle)
        enabled = if (value) enabled or required else enabled and required.inv()
    }

    val fieldAccessible get() = enabled and Flag.FIELD != 0

    fun check(function: GeneratedFunction) {
        if (function.visibility != KVisibility.PRIVATE && function.visibility != KVisibility.PROTECTED) return
        val method = if (function.flags.isSetter) Flag.SETTER_METHOD else Flag.GETTER_METHOD
        val required = if (shape and method != 0) method else Flag.FIELD
        if (enabled and required == 0) throw IllegalAccessException("Cannot access ${function.name} without isAccessible")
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
    val target: GeneratedFunction, override val grant: AccessGrant = AccessGrant(target.reference as? ProtectedEnumMethod),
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
    override val grant = AccessGrant(modifiers = target.flags.bits)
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
        if (!grant.fieldAccessible) throw IllegalAccessException("Enable isAccessible to read the delegate")
        return read(arrayOf(receiver))
    }
}

private class CheckedMutableProperty(read: GeneratedFunction, write: GeneratedFunction) :
    CheckedProperty(read), KMutableProperty1<Any?, Any?> {
    val writer = CheckedFunction(write, grant)
    override val setter get() = indexedSetter1(this)
    override fun set(receiver: Any?, value: Any?) { writer.call(receiver, value) }
}

/** Metadata lookup never invokes a callable or changes a grant. */
internal fun declarationOf(handle: KFunction<*>): GeneratedFunction? = when (handle) {
    is GeneratedFunction -> handle
    is BoundFunction -> handle.declaration
    is CheckedFunction -> handle.target
    else -> null
}

internal fun declarationReference(callable: KCallable<*>): KCallable<*> =
    (callable as? AccessControlled)?.identity ?: callable

/** Read the owner without calling KCallable.container, which was added to stdlib in Kotlin 2.5. */
public fun declarationOwner(callable: KCallable<*>): KClass<*>? {
    val reference = declarationReference(callable)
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
