package io.heapy.reflekt.invocation

import io.heapy.reflekt.model.*
import kotlin.coroutines.Continuation
import kotlin.jvm.internal.CallableReference
import kotlin.jvm.internal.ClassBasedDeclarationContainer
import kotlin.reflect.*

/** Declaration metadata and the binder entry points are shared by all indexed calls. */
internal abstract class InvocationView : IndexedInvoker {
    abstract val declaration: GeneratedFunction

    val variableHeaders: DescriptorVariables? get() {
        val variables = declaration.generics as? DescriptorVariables ?: return null
        return if (!variables.boundOnly || this is BoundFunction && descriptorProperty) variables else null
    }

    override val parameters: List<KParameter> get() = declaration.parameters
    override val typeParameters get() = declaration.variables.also { variableHeaders?.prepare() }
    override val isSuspend: Boolean get() = declaration.isSuspend

    override val visibility get() = declaration.reflectedVisibility
    override val isFinal get() = has(FUNCTION_FINAL)
    override val isOpen get() = has(FUNCTION_OPEN)
    override val isAbstract get() = has(FUNCTION_ABSTRACT)
    override val isInline get() = has(FUNCTION_INLINE)
    override val isOperator get() = has(FUNCTION_OPERATOR)
    override val isInfix get() = has(FUNCTION_INFIX)
    override val isExternal get() = has(FUNCTION_EXTERNAL)
    protected fun has(mask: Int) = declaration.bits and mask != 0

    override val name get() = declaration.reference.name
    @OptIn(ExperimentalCompanionExtensions::class)
    override val companionExtensionClass: KClass<*>? get() = null
    override val container: KDeclarationContainer? get() = (declaration.reference as? CallableReference)?.owner
    override val annotations get() = with(declaration) {
        if (isSetter || reference !is KProperty<*>) prepareMethodAnnotations()
        DeferredAnnotations.materialize(metadata, this@InvocationView is BoundFunction && this@InvocationView.descriptorProperty)
            ?: if (isSetter) (reference as KMutableProperty<*>).setter.annotations else reference.annotations
    }
    override val returnType: KType get() {
        val descriptor = variableHeaders
        descriptor?.prepare()
        return when {
            declaration.hasMarkedReturn && fullReferences -> declaration.reference.returnType
            descriptor != null -> descriptor.result
            else -> requireNotNull(declaration.signature.arguments.last().type)
        }
    }

    open fun checkAccess() = Unit

    final override fun dispatch(args: Arguments, continuation: Continuation<Any?>?): Any? =
        declaration.invoke(positional(args, continuation), args)

    final override fun <P> dispatchBy(
        args: Map<P, Any?>, keys: List<P>, continuation: Continuation<Any?>?, useOverrideDefaults: Boolean,
    ): Any? =
        named(args, keys, continuation, useOverrideDefaults)

    // PropertyReference.callBy exposes a raw JVM Map. Only this view supplies the parameter keys.
    fun dispatchPropertyBy(args: Map<*, *>) = named(args, parameters, null, true)

    override fun call(vararg args: Any?) = dispatch(args, null)
    final override fun callBy(args: Map<KParameter, Any?>) = dispatchBy(args, parameters, null, useOverrideDefaults = true)
}

internal class GeneratedFunction(
    @JvmField val reference: KCallable<*>, @JvmField val signature: KType,
    @JvmField val bits: Int, @JvmField val metadata: List<Annotation>?,
    @JvmField val generics: MethodVariables, @JvmField internal val body: (Arguments) -> Any?,
    parameters: List<KParameter>, @JvmField val getterAnnotations: List<Annotation>?, @JvmField val delegate: ((Arguments) -> Any?)?,
    @JvmField val callerHeaders: CallerHeaders? = null,
) : InvocationView() {
    val variables: List<KTypeParameter> get() = generics.source

    companion object {
        // Synthesized by the builder so ordinary invocations never scan the parameter table.
        const val UNBOXES_VALUES = 1 shl 28
        // Link-time only. Kotlin 2.4 hides the visibility of an inherited private
        // setter, but the original private bits must still govern calls.
        private const val INVISIBLE_INHERITED_SETTER = Int.MIN_VALUE

        private const val CALLER_METADATA = 1 shl 29
        private const val INSTANCE_RECEIVER = 1 shl 30
        private const val OBJECT_RECEIVER = 1 shl 28
        private const val ARITY_MASK = OBJECT_RECEIVER - 1
        private const val NEEDS_BINDING = Int.MIN_VALUE
    }

    override val declaration get() = this
    @JvmField val slots = parameters
    internal val localKeys: List<KParameter> get() {
        val descriptor = variableHeaders ?: return slots
        return keys ?: publishKeys(descriptor.keys(slots))
    }
    @Volatile private var keys: List<KParameter>? = null
    override val parameters get() = if (!fullReferences) localKeys
        else keys ?: publishKeys(ParameterKeys.of(reference, slots, bits))

    // Building keys can invoke application code. Only publish the finished list under
    // the lock so racing readers can all use their keys in identity-based maps.
    @Synchronized private fun publishKeys(candidate: List<KParameter>) = keys ?: candidate.also { keys = it }

    fun ownsNativeKeys(input: List<*>) = reference is SharedFunction && input !== slots && input === keys

    val isConstructor get() = has(FUNCTION_CONSTRUCTOR)

    fun prepareMethodAnnotations() {
        val headers = callerHeaders ?: return
        if (headers.descriptorConstructor || hasMethodAnnotations) {
            callerAnnotations?.read()
            headers.read()
        }
    }

    val reflectedVisibility get() = when (bits and (FUNCTION_VISIBILITY_MASK or INVISIBLE_INHERITED_SETTER)) {
        FUNCTION_PUBLIC -> KVisibility.PUBLIC
        FUNCTION_PROTECTED -> if (reference is ProtectedEnumMethod && reference.isFinalizer) null else KVisibility.PROTECTED
        FUNCTION_INTERNAL -> KVisibility.INTERNAL
        FUNCTION_PRIVATE -> KVisibility.PRIVATE
        else -> null
    }

    fun inheritedBits(jvmDispatch: Boolean): Int {
        val inherited = bits and (FUNCTION_DECLARED or INVISIBLE_INHERITED_SETTER).inv()
        return if (!jvmDispatch && isSetter && bits and FUNCTION_VISIBILITY_MASK == FUNCTION_PRIVATE)
            inherited or INVISIBLE_INHERITED_SETTER else inherited
    }

    fun requiresAccess(defaults: Boolean) = requiresAccess(bits, defaults)

    val hasInternalGetter get() = has(FUNCTION_INTERNAL_GETTER)
    val hasMethodAnnotations get() = has(FUNCTION_METHOD_ANNOTATIONS)
    val hasInheritedBridge get() = has(FUNCTION_INHERITED_BRIDGE)
    val checkedBody get() = has(FUNCTION_CHECKED_BODY)
    val hasMarkedReturn get() = has(FUNCTION_MARKED_RETURN)
    val isPrimary get() = has(FUNCTION_PRIMARY)
    val isDeclared get() = has(FUNCTION_DECLARED)
    val isStatic get() = has(FUNCTION_STATIC)
    val callerAnnotations get() = if (has(FUNCTION_CALL_ANNOTATIONS))
        (if (isSetter) getterAnnotations else metadata) as? DeferredAnnotations else null
    val delegatesDefaults get() = has(FUNCTION_DELEGATED_DEFAULTS)
    val isSetter get() = has(FUNCTION_SETTER)
    val isExtension get() = has(FUNCTION_EXTENSION)
    override val isSuspend get() = has(FUNCTION_SUSPEND)
    val isLateinit get() = has(FUNCTION_LATEINIT)
    val isConst get() = has(FUNCTION_CONST)
    // The JVM arity limit leaves the high bits free for receiver and caller checks.
    private val layout: Int
    init {
        val first = slots.firstOrNull()
        val instance = !isConstructor && first?.kind == KParameter.Kind.INSTANCE
        val singleton = first is ParameterMetadata && first.objectReceiver
        // Bound property views can expose descriptor headers hidden on the declaration.
        val caller = callerHeaders != null || generics is DescriptorVariables || has(FUNCTION_CALL_ANNOTATIONS)
        val bind = caller || isSuspend || bits and UNBOXES_VALUES != 0
        layout = slots.size or (if (bind) NEEDS_BINDING else 0) or (if (caller) CALLER_METADATA else 0) or
            (if (instance) INSTANCE_RECEIVER else 0) or (if (singleton) OBJECT_RECEIVER else 0)
    }
    val parameterCount get() = layout and ARITY_MASK
    // Negative when the binder needs caller preparation, value-class checks or a continuation.
    val plainArity get() = layout and (NEEDS_BINDING or ARITY_MASK)
    val hasCallerMetadata get() = layout and CALLER_METADATA != 0
    val hasInstanceReceiver get() = layout and INSTANCE_RECEIVER != 0
    val hasObjectReceiver get() = layout and OBJECT_RECEIVER != 0
    // Resolve the scalar entry once. Repeating an interface cast at a call site with many
    // receiver classes costs more than reading the cached target.
    private val pair = if (has(FUNCTION_PAIR_BODY)) body as PairInvoker else null
    private val triple = if (checkedBody && parameterCount == 3 && !isSuspend) body as? TripleInvoker else null

    internal fun invoke(args: Arguments, caller: Arguments?): Any? {
        if (checkedBody) return try {
            if (triple != null) triple.invokeTriple(args[0], args[1], args[2]) else body(args)
        } catch (bad: IllegalArgumentException) {
            initializeOwner()
            throw bad
        }
        // Java callers can alias their vararg array from inside a throwing target.
        // Keep short calls in locals. Only longer borrowed arrays need eager validation.
        val checkBefore = args.size > 3 && args === caller
        if (checkBefore) validateArguments(args)
        // Direct bounds checks avoid verifying the stdlib's array utilities on the first call.
        val first = if (args.isNotEmpty()) args[0] else null
        val second = if (args.size > 1) args[1] else null
        val third = if (args.size > 2) args[2] else null
        return try {
            // Use the captured slots directly only when the producer guarantees the same scalar body.
            if (pair != null) pair.invokePair(first, second) else body(args)
        } catch (cause: Throwable) {
            throw failure(cause, checkBefore, if (args === caller) null else args, first, second, third)
        }
    }

    internal fun failure(
        cause: Throwable, checked: Boolean, owned: Arguments?, first: Any?, second: Any?, third: Any?,
    ): Throwable {
        if (!checked && (cause is ClassCastException || cause is NullPointerException || cause is IllegalArgumentException)) {
            validateArguments(owned ?: arrayOf(first, second, third))
        }
        return invocationFailure(cause, if (cause is Error) initializationOwner()?.kotlin else null)
    }

    private fun initializationOwner(): Class<*>? =
        if (isConstructor || isStatic) (container as? ClassBasedDeclarationContainer)?.jClass else null

    // Reflection enters the owner after binding but before converting supplied arguments.
    // A valid new or invokestatic already does this. A rejected conversion needs an explicit check.
    internal fun initializeOwner() {
        initialize(initializationOwner() ?: return)
    }

    override fun call(vararg args: Any?): Any? = invoke(unboundArguments(args), args)
}
