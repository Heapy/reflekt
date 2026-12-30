package io.heapy.reflekt.access

import io.heapy.reflekt.invocation.fullReferences
import io.heapy.reflekt.model.*
import io.heapy.reflekt.invocation.BoundFunction
import io.heapy.reflekt.invocation.InvocationView
import io.heapy.reflekt.invocation.validateArguments
import io.heapy.reflekt.invocation.GeneratedFunction
import io.heapy.reflekt.invocation.ProtectedEnumMethod
import io.heapy.reflekt.invocation.SharedFunction
import io.heapy.reflekt.metadata.ClassMetadata
import kotlin.jvm.functions.FunctionN
import kotlin.jvm.internal.CallableReference
import kotlin.jvm.internal.FunctionReference
import kotlin.jvm.internal.FunctionReferenceImpl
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

    fun requiredMask(function: GeneratedFunction): Int {
        if (!function.restricted) return 0
        val method = if (function.isSetter) FUNCTION_SETTER_METHOD else FUNCTION_GETTER_METHOD
        return if (shape and method != 0) method else FUNCTION_FIELD
    }

    override fun invoke(function: GeneratedFunction) = check(function, requiredMask(function))

    fun check(function: GeneratedFunction, required: Int) {
        if (required != 0 && enabled and required == 0) throw IllegalAccessException("Cannot access ${function.name} without isAccessible")
    }
}

internal val GeneratedFunction.restricted: Boolean
    get() = requiresAccess(defaults = false)

internal class CheckedFunction(
    override val declaration: GeneratedFunction, @JvmField val grant: AccessGrant,
) : InvocationView(), CheckedCalls {
    override val arity get() = declaration.parameterCount + if (declaration.isSuspend) 1 else 0
    // Only the required bit is stable. A property and its accessors can change the grant between calls.
    private val required = grant.requiredMask(declaration)
    override fun checkAccess() = grant.check(declaration, required)

    override fun equals(other: Any?): Boolean {
        if (other !is KCallable<*>) return false
        val identity = declaration.reference
        val key = declarationReference(other)
        if (key !== other || other is CallableReference) return identity == key
        // JVM references compare a custom KCallable to compute(), which may be a Full handle.
        val reflected = (identity as? CallableReference)?.compute()
        return reflected !is CallableReference && reflected == other
    }

    override fun hashCode() = declaration.reference.hashCode()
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

/** Metadata lookup never invokes a callable or changes a grant. */
internal fun declarationOf(handle: KFunction<*>?): GeneratedFunction? = (handle as? InvocationView)?.declaration

private fun KCallable<*>.checkedReader() = if (this is CheckedFunction) this else checkedAccessor(this, false)

internal fun declarationReference(callable: KCallable<*>): KCallable<*> =
    callable.checkedReader()?.declaration?.reference ?: callable

/** Captured contexts became part of JVM reference equality in Kotlin 2.5. */
@OptIn(ExperimentalContextParameters::class)
internal fun CallableReference?.boundContexts(): Array<out Any?>? =
    if (KotlinVersion.CURRENT.isAtLeast(2, 5)) this?.getBoundContextArguments() else null

/** Read the owner without calling KCallable.container, which was added to stdlib in Kotlin 2.5. */
public fun declarationOwner(callable: KCallable<*>): KClass<*>? {
    val reference = declarationReference(callable)
    return (reference as? CallableReference)?.owner as? KClass<*>
}

@OptIn(ExperimentalContextParameters::class)
internal fun GeneratedFunction.isContextProperty(): Boolean {
    if (reference !is KProperty<*> || slots.isEmpty()) return false
    for (parameter in slots) if (parameter.kind == KParameter.Kind.CONTEXT) return true
    return false
}

internal fun ClassMetadata.requiresView(fn: GeneratedFunction): Boolean {
    if (fn.isContextProperty() || fn.visibility != KVisibility.PUBLIC || fn.delegate != null) return true
    // Wide source references implement a vararg interface. A newly inherited JVM key lacks invoke entirely.
    if (fn.reference is FunctionN<*> || fn.reference.javaClass == FunctionReferenceImpl::class.java) return true
    val setter = setters[fn.reference] ?: return false
    return setter.visibility != KVisibility.PUBLIC
}

// These reference-shaped views own their grants. Resolving their declaration again would lose the grant.
internal fun CallableReference.isAccessView(): Boolean = this is CheckedProperty || this is FunctionHandle

internal fun ClassMetadata.expose(reference: KCallable<*>): KCallable<*> {
    val fn = functions[reference] ?: return reference
    if (!requiresView(fn)) return reference
    return CheckedHandles.create(this, fn)
}

internal object CheckedHandles {
    fun create(metadata: ClassMetadata, fn: GeneratedFunction): KCallable<*> {
        val reference = fn.reference
        if (reference is KFunction<*>) {
            val reader = CheckedFunction(fn, AccessGrant(reference as? ProtectedEnumMethod, modifiers = 0))
            return if (fullReferences && reference is FunctionReference) FunctionHandle(reader, reference) else reader
        }
        val setter = metadata.setters[reference]
        return when {
            fn.isContextProperty() -> if (setter == null) CheckedProperty(fn, null) else CheckedContextVariable(fn, setter)
            setter != null -> CheckedUnaryVariable(fn, setter)
            else -> CheckedUnaryProperty(fn, null)
        }
    }
}

// A generated declaration never owns a handle's grant. Its checked view does.
public fun hasAccessGrant(reference: KCallable<*>): Boolean = reference !is SharedFunction && reference.grant() != null

internal fun checkedAccessor(reference: KCallable<*>, setter: Boolean): CheckedFunction? =
    when (reference) {
        is CheckedProperty -> if (setter) reference.writer else reference.reader
        is FunctionHandle -> reference.reader
        else -> null
    }

internal fun KCallable<*>.grant(): AccessGrant? =
    if (this is BoundFunction) guard as? AccessGrant else checkedReader()?.grant

internal fun readMember(property: KProperty<*>, function: KFunction<*>): KProperty.Getter<*> = when (property) {
    is KProperty0<*> -> Getter0(property, function)
    is KProperty1<*, *> -> Getter1(property, function)
    is KProperty2<*, *, *> -> Getter2(property, function)
    else -> property.getter
}

internal fun writeMember(property: KMutableProperty<*>, function: KFunction<*>): KMutableProperty.Setter<*> = when (property) {
    is KMutableProperty0<*> -> Setter0(property, function)
    is KMutableProperty1<*, *> -> Setter1(property, function)
    is KMutableProperty2<*, *, *> -> Setter2(property, function)
    else -> property.setter
}

internal fun readMember(property: KProperty<*>, target: Lazy<KFunction<*>>): KProperty.Getter<*> = when (property) {
    is KProperty0<*> -> Getter0(property, target)
    is KProperty1<*, *> -> Getter1(property, target)
    is KProperty2<*, *, *> -> Getter2(property, target)
    else -> property.getter
}

internal fun writeMember(property: KMutableProperty<*>, target: Lazy<KFunction<*>>): KMutableProperty.Setter<*> = when (property) {
    is KMutableProperty0<*> -> Setter0(property, target)
    is KMutableProperty1<*, *> -> Setter1(property, target)
    is KMutableProperty2<*, *, *> -> Setter2(property, target)
    else -> property.setter
}

// The accessor supplies the declared result type of both call and callBy on the same indexed function.
@Suppress("UNCHECKED_CAST")
internal fun <R> Accessor<R, *, *>.accessorResult(value: Any?): R = value as R
