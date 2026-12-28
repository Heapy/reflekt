package io.heapy.reflekt.access

import io.heapy.reflekt.model.*
import io.heapy.reflekt.invocation.BoundFunction
import io.heapy.reflekt.invocation.InvocationView
import io.heapy.reflekt.invocation.validateArguments
import io.heapy.reflekt.invocation.GeneratedFunction
import io.heapy.reflekt.invocation.ProtectedEnumMethod
import io.heapy.reflekt.metadata.ClassMetadata
import kotlin.jvm.functions.FunctionN
import kotlin.jvm.internal.CallableReference
import kotlin.jvm.internal.ClassReference
import kotlin.jvm.internal.FunctionReference
import kotlin.jvm.internal.FunctionReferenceImpl
import kotlin.jvm.internal.PropertyReference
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
    get() = flags.requiresAccess(defaults = false)

internal class CheckedFunction(
    target: GeneratedFunction, val grant: AccessGrant,
) : InvocationView(target), CheckedCalls {
    override val arity get() = declaration.parameterCount + if (declaration.isSuspend) 1 else 0
    override fun checkAccess() = grant(declaration)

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

// Full recognizes only its own implementations or JVM references in equals().
internal open class CheckedProperty(
    read: GeneratedFunction, setter: GeneratedFunction?,
) : PropertyReference() {
    val reader = CheckedFunction(read, AccessGrant(inherited = null, modifiers = read.flags.bits))
    val writer = if (setter == null) null else CheckedFunction(setter, reader.grant)
    protected val target get() = reader.declaration
    // User-provided properties can have no JVM declaration.
    private val source get() = target.reference as? CallableReference
    override fun getOwner() = source?.owner
    override fun getSignature() = source?.signature
    override fun getBoundReceiver(): Any? {
        val reference = source ?: return NO_RECEIVER
        return reference.boundReceiver
    }
    @OptIn(ExperimentalContextParameters::class)
    override fun getBoundContextArguments() = source.boundContexts()
    override fun computeReflected(): KCallable<*> = source?.compute() ?: this
    override val name get() = target.name
    override fun equals(other: Any?) = reader == other
    override fun hashCode() = reader.hashCode()
    protected val checkedWriter get() = checkNotNull(writer).unitResult()
    override val isConst get() = target.flags.isConst
    override val isLateinit get() = target.flags.isLateinit
    override val isFinal get() = target.isFinal
    override val isAbstract get() = target.isAbstract
    override val isOpen get() = target.isOpen
    override val isSuspend get() = target.isSuspend
    override val visibility get() = target.visibility
    override val returnType get() = target.returnType
    override val annotations get() = target.annotations
    override val parameters get() = target.parameters
    override val typeParameters get() = target.typeParameters
    override val container get() = target.container
    @OptIn(ExperimentalCompanionExtensions::class)
    override val companionExtensionClass get() = target.companionExtensionClass
    override fun call(vararg args: Any?) = reader.dispatch(args, null)
    override fun callBy(args: Map<Any?, Any?>) = reader.dispatchBy(args, parameters, null, true)
    override val getter: KProperty.Getter<Any?> get() = Getter(this, reader)
    protected fun readHandle() = readMember(this as KProperty1<*, *>, reader)
    protected fun writeHandle() = writeMember(this as KMutableProperty1<*, *>, checkedWriter)
    protected fun writeContext() = Setter(this as KMutableProperty<*>, checkedWriter)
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
internal fun declarationOf(handle: KFunction<*>?): GeneratedFunction? = when (handle) {
    is GeneratedFunction -> handle
    is InvocationView -> handle.declaration
    else -> null
}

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
    if (reference !is KProperty<*> || parameters.isEmpty()) return false
    for (parameter in parameters) if (parameter.kind == KParameter.Kind.CONTEXT) return true
    return false
}

internal fun ClassMetadata.requiresView(fn: GeneratedFunction): Boolean {
    if (fn.isContextProperty() || fn.visibility != KVisibility.PUBLIC || fn.delegate != null) return true
    // Wide source references implement a vararg interface. A newly inherited JVM key lacks invoke entirely.
    if (fn.reference is FunctionN<*> || fn.reference.javaClass == FunctionReferenceImpl::class.java) return true
    val setter = setters[fn.reference] ?: return false
    return setter.visibility != KVisibility.PUBLIC
}

// The stdlib chooses one reflection backend per defining loader.
private val fullReferences = Any::class !is ClassReference

// These reference-shaped views own their grants. Resolving their declaration again would lose the grant.
internal fun CallableReference.isAccessView(): Boolean = this is CheckedProperty || this is FunctionHandle

internal fun ClassMetadata.expose(reference: KCallable<*>): KCallable<*> {
    val fn = functions[reference] ?: return reference
    if (!requiresView(fn)) return reference
    val setter = setters[reference]
    return when {
        reference is KFunction<*> -> {
            val reader = CheckedFunction(fn, AccessGrant(fn.reference as? ProtectedEnumMethod, modifiers = 0))
            if (fullReferences && reference is FunctionReference) FunctionHandle(reader, reference) else reader
        }
        fn.isContextProperty() -> if (setter == null) CheckedProperty(fn, null) else CheckedContextVariable(fn, setter)
        setter != null -> CheckedUnaryVariable(fn, setter)
        else -> CheckedUnaryProperty(fn, null)
    }
}

public fun hasAccessGrant(reference: KCallable<*>): Boolean = reference.grant() != null

internal fun checkedAccessor(reference: KCallable<*>, setter: Boolean): CheckedFunction? =
    when (reference) {
        is CheckedProperty -> if (setter) reference.writer else reference.reader
        is FunctionHandle -> reference.reader
        else -> null
    }

internal fun KCallable<*>.grant(): AccessGrant? =
    if (this is BoundFunction) guard as? AccessGrant else checkedReader()?.grant

// Both the indexed setter slot and the checked writer have the JVM return type Unit.
@Suppress("UNCHECKED_CAST")
internal fun KFunction<*>.unitResult(): KFunction<Unit> = this as KFunction<Unit>

internal fun <T, V> readMember(property: KProperty1<T, V>, function: KFunction<V>): KProperty1.Getter<T, V> =
    Getter1(property, function)

internal fun <T, V> writeMember(property: KMutableProperty1<T, V>, function: KFunction<Unit>): KMutableProperty1.Setter<T, V> =
    Setter1(property, function)
