package io.heapy.reflekt.access

import io.heapy.reflekt.model.*
import io.heapy.reflekt.invocation.BoundFunction
import io.heapy.reflekt.invocation.InvocationView
import io.heapy.reflekt.invocation.validateArguments
import io.heapy.reflekt.invocation.GeneratedFunction
import io.heapy.reflekt.invocation.ProtectedEnumMethod
import io.heapy.reflekt.metadata.ClassMetadata
import kotlin.jvm.internal.CallableReference
import kotlin.reflect.*

/** Access grants belong to one result, never to the shared catalog. */
internal class AccessGrant(private val inherited: ProtectedEnumMethod?, modifiers: Int) : (GeneratedFunction) -> Unit {
    private val shape = if (modifiers and FUNCTION_ACCESS_MASK == 0) FUNCTION_FIELD else modifiers and FUNCTION_ACCESS_MASK
    @Volatile private var enabled = 0

    // Full and Lite update a backing field alongside the selected getter or setter method.
    private fun mask(handle: KCallable<*>) = shape and when (handle) {
        is KProperty.Getter<*> -> FUNCTION_FIELD or FUNCTION_GETTER_METHOD
        is KMutableProperty.Setter<*> -> FUNCTION_FIELD or FUNCTION_SETTER_METHOD
        else -> FUNCTION_ACCESS_MASK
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

    val fieldAccessible get() = enabled and FUNCTION_FIELD != 0

    override fun invoke(function: GeneratedFunction) {
        if (!function.restricted) return
        val method = if (function.flags.isSetter) FUNCTION_SETTER_METHOD else FUNCTION_GETTER_METHOD
        val required = if (shape and method != 0) method else FUNCTION_FIELD
        if (enabled and required == 0) throw IllegalAccessException("Cannot access ${function.name} without isAccessible")
    }
}

internal val GeneratedFunction.restricted: Boolean
    get() = visibility == KVisibility.PRIVATE || visibility == KVisibility.PROTECTED

internal interface AccessControlled {
    val grant: AccessGrant
    val identity: KCallable<*>

    fun sameDeclaration(other: Any?): Boolean = when (other) {
        is AccessControlled -> identity == other.identity
        is kotlin.jvm.internal.CallableReference -> identity == other
        else -> false
    }
}

internal class CheckedFunction(
    target: GeneratedFunction, override val grant: AccessGrant,
) : InvocationView(target), AccessControlled {
    override val identity get() = declaration.reference
    override fun equals(other: Any?) = sameDeclaration(other)
    override fun hashCode() = identity.hashCode()
    override fun checkAccess() = grant(declaration)
}

private open class CheckedProperty(
    protected val target: GeneratedFunction, setter: GeneratedFunction?,
) : KProperty<Any?>, KCallable<Any?> by target, AccessControlled {
    override val identity get() = target.reference
    override fun equals(other: Any?) = sameDeclaration(other)
    override fun hashCode() = identity.hashCode()
    override val grant = AccessGrant(inherited = null, modifiers = target.flags.bits)
    val reader = CheckedFunction(target, grant)
    val writer = if (setter == null) null else CheckedFunction(setter, grant)
    protected val checkedWriter get() = checkNotNull(writer).unitResult()
    override val isConst get() = target.flags.isConst
    override val isLateinit get() = target.flags.isLateinit
    override fun call(vararg args: Any?) = reader.call(*args)
    override fun callBy(args: Map<KParameter, Any?>) = reader.callBy(args)
    override val getter: KProperty.Getter<Any?> get() = Getter(this, reader)
}

private class ContextVariable(read: GeneratedFunction, write: GeneratedFunction) :
    CheckedProperty(read, write), KMutableProperty<Any?> {
    override val setter: KMutableProperty.Setter<Any?> get() = Setter(this, checkedWriter)
}

private open class UnaryProperty(read: GeneratedFunction, write: GeneratedFunction?) :
    CheckedProperty(read, write), KProperty1<Any?, Any?> {
    override fun invoke(receiver: Any?) = get(receiver)
    override fun get(receiver: Any?) = reader.call(receiver)
    override val getter get() = readMember(this, reader)
    override fun getDelegate(receiver: Any?) = target.readDelegate(receiver, grant)
}

internal fun GeneratedFunction.readDelegate(receiver: Any?, grant: AccessGrant): Any? {
    val read = delegate ?: return null
    // Field.get checks a missing instance before access, but a foreign instance after it.
    if (receiver == null) throw NullPointerException()
    if (!grant.fieldAccessible) throw IllegalAccessException("Enable isAccessible to read the delegate")
    val arguments = arrayOf(receiver)
    validateArguments(arguments)
    return read(arguments)
}

private class CheckedMutableProperty(read: GeneratedFunction, write: GeneratedFunction) :
    UnaryProperty(read, write), KMutableProperty1<Any?, Any?> {
    override val setter get() = writeMember(this, checkedWriter)
    override fun set(receiver: Any?, value: Any?) { checkedWriter.call(receiver, value) }
}

/** Metadata lookup never invokes a callable or changes a grant. */
internal fun declarationOf(handle: KFunction<*>?): GeneratedFunction? = when (handle) {
    is GeneratedFunction -> handle
    is InvocationView -> handle.declaration
    else -> null
}

internal fun declarationReference(callable: KCallable<*>): KCallable<*> =
    (callable as? AccessControlled)?.identity ?: callable

/** Read the owner without calling KCallable.container, which was added to stdlib in Kotlin 2.5. */
public fun declarationOwner(callable: KCallable<*>): KClass<*>? {
    val reference = declarationReference(callable)
    return (reference as? CallableReference)?.owner as? KClass<*>
}

@OptIn(ExperimentalContextParameters::class)
internal fun GeneratedFunction.isContextProperty(): Boolean {
    if (reference !is KProperty<*> || parameters.isEmpty()) return false
    for (parameter in parameters) if (parameter.kind == KParameter.Kind.CONTEXT) return true
    return false
}

internal fun ClassMetadata.requiresGrant(fn: GeneratedFunction): Boolean {
    if (fn.isContextProperty() || fn.visibility != KVisibility.PUBLIC || fn.delegate != null) return true
    val setter = setters[fn.reference] ?: return false
    return setter.visibility != KVisibility.PUBLIC
}

internal fun ClassMetadata.expose(reference: KCallable<*>): KCallable<*> {
    val fn = functions[reference] ?: return reference
    if (!requiresGrant(fn)) return reference
    val setter = setters[reference]
    return when {
        reference is KFunction<*> -> CheckedFunction(fn, AccessGrant(fn.reference as? ProtectedEnumMethod, modifiers = 0))
        fn.isContextProperty() -> if (setter == null) CheckedProperty(fn, null) else ContextVariable(fn, setter)
        setter != null -> CheckedMutableProperty(fn, setter)
        else -> UnaryProperty(fn, null)
    }
}

public fun hasAccessGrant(reference: KCallable<*>): Boolean = reference.grant() != null

internal fun checkedAccessor(reference: KCallable<*>, setter: Boolean): KFunction<Any?>? =
    if (setter) (reference as? CheckedProperty)?.writer else (reference as? CheckedProperty)?.reader

internal fun KCallable<*>.grant(): AccessGrant? = when (this) {
    is AccessControlled -> grant
    is BoundFunction -> guard as? AccessGrant
    else -> null
}

// Both the indexed setter slot and the checked writer have the JVM return type Unit.
@Suppress("UNCHECKED_CAST")
internal fun KFunction<*>.unitResult(): KFunction<Unit> = this as KFunction<Unit>

internal fun <T, V> readMember(property: KProperty1<T, V>, function: KFunction<V>): KProperty1.Getter<T, V> =
    Getter1(property, function)

internal fun <T, V> writeMember(property: KMutableProperty1<T, V>, function: KFunction<Unit>): KMutableProperty1.Setter<T, V> =
    Setter1(property, function)
