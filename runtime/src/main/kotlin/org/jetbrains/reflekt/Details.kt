package org.jetbrains.reflekt

import kotlin.jvm.internal.CallableReference
import kotlin.reflect.*
import kotlin.reflect.full.*

/** Populated once, on first reflective use of a class. Discovery needs only the smaller type index. */
class Details internal constructor() {
    internal val values = mutableMapOf<String, Any?>()
    internal val functions = mutableMapOf<KCallable<*>, GeneratedFunction>()
    internal val setters = mutableMapOf<KCallable<*>, GeneratedFunction>()

    fun put(name: String, value: Any?) { values[name] = value }

    fun add(
        reference: KCallable<*>, signature: KType, flags: String, annotations: List<Annotation>?,
        invoke: (Arguments) -> Any?,
    ) {
        val function = GeneratedFunction(reference, signature, flags.split(' ').toSet(), annotations, invoke)
        (if ("setter" in function.flags) setters else functions)[reference] = function
        last = function
    }

    private lateinit var last: GeneratedFunction

    fun parameter(name: String?, kind: String, optional: Boolean, vararg: Boolean, annotations: List<Annotation>?) {
        last.parameter(name, KParameter.Kind.valueOf(kind), optional, vararg, annotations)
    }
}

class Arguments internal constructor(private val values: Array<out Any?>) {
    fun value(index: Int): Any? = values[index]
    fun omitted(index: Int) = values[index] === Missing
}

private object Missing

private class Parameter(
    override val index: Int, override val name: String?, override val type: KType,
    override val kind: KParameter.Kind, override val isOptional: Boolean, override val isVararg: Boolean,
    private val metadata: List<Annotation>?, private val reference: KCallable<*>,
) : KParameter {
    override val annotations get() = metadata ?: reference.parameters[index].annotations
    override fun toString() = name ?: kind.name
}

internal class GeneratedFunction(
    private val reference: KCallable<*>, private val signature: KType,
    val flags: Set<String>, private val metadata: List<Annotation>?,
    private val invoke: (Arguments) -> Any?,
) : KFunction<Any?> {
    private val inputs = mutableListOf<KParameter>()
    fun parameter(name: String?, kind: KParameter.Kind, optional: Boolean, vararg: Boolean, annotations: List<Annotation>?) {
        val index = inputs.size
        inputs += Parameter(index, name, requireNotNull(signature.arguments[index].type), kind, optional, vararg, annotations, reference)
    }

    override val name get() = reference.name
    @OptIn(ExperimentalCompanionExtensions::class)
    override val companionExtensionClass: KClass<*>? get() = null
    override val container: KDeclarationContainer? get() = (reference as? CallableReference)?.owner
    override val parameters: List<KParameter> get() = inputs
    override val annotations get() = metadata ?: reference.annotations
    override val returnType get() = requireNotNull(signature.arguments.last().type)
    override val typeParameters get() = emptyList<KTypeParameter>()
    override val visibility get() = KVisibility.PUBLIC
    override val isFinal get() = "FINAL" in flags
    override val isOpen get() = "OPEN" in flags
    override val isAbstract get() = "ABSTRACT" in flags
    override val isInline get() = "inline" in flags
    override val isOperator get() = "operator" in flags
    override val isInfix get() = "infix" in flags
    override val isExternal get() = "external" in flags
    override val isSuspend get() = false

    override fun call(vararg args: Any?): Any? {
        require(args.size == inputs.size) { "$name expects ${inputs.size} arguments, got ${args.size}" }
        return invoke(Arguments(args))
    }

    override fun callBy(args: Map<KParameter, Any?>): Any? {
        val values = Array<Any?>(inputs.size) { index ->
            val parameter = inputs[index]
            when {
                parameter in args -> args[parameter]
                parameter.isOptional || parameter.isVararg -> Missing
                else -> throw IllegalArgumentException("Missing argument $parameter for $name")
            }
        }
        return invoke(Arguments(values))
    }
}

private fun KCallable<*>.details(): Details? {
    val owner = (this as? CallableReference)?.owner as? KClass<*> ?: return null
    return catalog.types[owner]?.details
}

@Suppress("UNCHECKED_CAST")
fun <T> indexedFunction(reference: KFunction<T>): KFunction<T> =
    reference.details()?.functions?.get(reference) as? KFunction<T> ?: reference

@Suppress("UNCHECKED_CAST")
fun <T> indexedCallable(reference: KCallable<T>): KCallable<T> =
    reference.details()?.functions?.get(reference) as? KCallable<T> ?: reference

@Suppress("UNCHECKED_CAST")
fun <T, V> indexedSetter(property: KMutableProperty1<T, V>): KMutableProperty1.Setter<T, V> {
    val function = property.details()?.setters?.get(property) as? KFunction<Unit> ?: return property.setter
    return object : KMutableProperty1.Setter<T, V>, KFunction<Unit> by function {
        override val property get() = property
        override fun invoke(receiver: T, value: V) = property.set(receiver, value)
    }
}

fun indexedInstanceParameter(reference: KCallable<*>) =
    indexedCallable(reference).parameters.singleOrNull { it.kind == KParameter.Kind.INSTANCE }

fun indexedExtensionReceiverParameter(reference: KCallable<*>) =
    indexedCallable(reference).parameters.singleOrNull { it.kind == KParameter.Kind.EXTENSION_RECEIVER }

fun indexedValueParameters(reference: KCallable<*>) =
    indexedCallable(reference).parameters.filter { it.kind == KParameter.Kind.VALUE }

fun indexedFindParameterByName(reference: KCallable<*>, name: String) =
    indexedCallable(reference).parameters.singleOrNull { it.name == name }
