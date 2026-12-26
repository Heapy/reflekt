package io.heapy.reflekt.plugin.generation

import io.heapy.reflekt.Optimization
import io.heapy.reflekt.plugin.optimization.SharedReferences
import io.heapy.reflekt.plugin.optimization.hasPlainClassFacts
import io.heapy.reflekt.plugin.optimization.hasPlainSignature
import io.heapy.reflekt.plugin.optimization.hasStandardAnyParameters
import io.heapy.reflekt.plugin.CompilerSymbols
import io.heapy.reflekt.plugin.enumValue
import kotlin.reflect.KVariance
import org.jetbrains.kotlin.types.Variance
import io.heapy.reflekt.ClassOperation
import io.heapy.reflekt.Completeness
import io.heapy.reflekt.FunctionModifiers
import io.heapy.reflekt.plugin.analysis.*
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.backend.common.lower.DeclarationIrBuilder
import org.jetbrains.kotlin.descriptors.*
import org.jetbrains.kotlin.ir.builders.declarations.addValueParameter
import org.jetbrains.kotlin.ir.builders.declarations.buildFun
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.ir.builders.*
import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.expressions.*
import org.jetbrains.kotlin.ir.expressions.impl.IrClassReferenceImpl
import org.jetbrains.kotlin.ir.types.*
import org.jetbrains.kotlin.ir.util.*

private const val ROWS_PER_METHOD = 48

/** Keep reflective operations in a separate lazy initializer for each indexed class. */
internal class MetadataGenerator(
    private val plugin: IrPluginContext,
    private val details: IrClass,
    private val symbols: CompilerSymbols,
    disabled: Set<Optimization>,
) {
    private val shared = if (Optimization.SHARED_REFERENCES in disabled) null else SharedReferences(plugin, symbols)
    private val compact = Optimization.COMPACT_METADATA !in disabled
    private val builtins = plugin.irBuiltIns
    private val members = MemberGenerator(plugin, symbols)
    private fun IrClass.method(name: String) = symbols.method(this, name)
    private val complete = details.method("complete")
    private val add = details.method("add")
    private val parameter = details.method("parameter")
    private val inputs = (add.parameters.last().type as IrSimpleType).arguments.first().typeOrNull!!
    private val value = symbols.arrayGet
    private val invokers = InvokerGenerator(plugin, symbols, inputs)
    private val typeOf = symbols.typeOf

    fun property(builder: IrBuilderWithScope, parent: IrSimpleFunction, target: IrProperty) =
        members.property(builder, parent, target)

    fun topLevelProperty(builder: IrBuilderWithScope, parent: IrSimpleFunction, target: IrProperty) =
        builder.lambda(plugin, parent, details.defaultType, builtins.unitType) { initializer, sink ->
            emit(initializer, sink, requireNotNull(target.getter), target)
            target.setter?.let { emit(initializer, sink, it, target) }
        }

    fun topLevel(builder: IrBuilderWithScope, parent: IrSimpleFunction, target: IrSimpleFunction) =
        builder.lambda(plugin, parent, details.defaultType, builtins.unitType) { initializer, sink -> emit(initializer, sink, target) }

    fun constructors(builder: IrBuilderWithScope, parent: IrSimpleFunction, owner: IrClass): IrExpression? {
        if (owner.kind != ClassKind.CLASS || owner.modality !in setOf(Modality.OPEN, Modality.FINAL) ||
            owner.isInner || owner.typeParameters.isNotEmpty()) return null
        return builder.lambda(plugin, parent, details.defaultType, builtins.unitType) { initializer, sink ->
            emitConstructors(initializer, sink, owner, null)
        }
    }

    private fun IrBlockBodyBuilder.store(sink: IrValueParameter, operation: ClassOperation, value: IrExpression) {
        +irCall(details.method(operation.kotlinName)).apply {
            arguments[0] = irGet(sink)
            arguments[1] = value
        }
    }

    private fun IrBlockBodyBuilder.markComplete(sink: IrValueParameter, mask: Int) {
        if (mask != 0) +irCall(complete).apply {
            arguments[0] = irGet(sink)
            arguments[1] = irInt(mask)
        }
    }

    private fun IrBlockBodyBuilder.emitConstructors(
        initializer: IrSimpleFunction, sink: IrValueParameter, owner: IrClass, generic: GenericTokens?,
    ) {
        if (owner.primaryConstructor == null) markComplete(sink, Completeness.PRIMARY)
        val complete = emitRows(initializer, sink, generic, "constructors", owner.constructors.toList()) { fn, input, tokens, ctor ->
            canGenerateInvoker(ctor) && emit(fn, input, ctor, generic = tokens)
        }
        if (complete) markComplete(sink, Completeness.CONSTRUCTORS)
    }

    fun generate(builder: IrBuilderWithScope, parent: IrSimpleFunction, owner: IrClass, separateConstructors: Boolean) =
        builder.lambda(plugin, parent, details.defaultType, builtins.unitType) { initializer, sink ->
            val tokens = if (owner.typeParameters.isEmpty() || owner.isInner) null else GenericTokens(this, sink, owner)
            val generic = tokens?.takeIf { it.declare() }
            if (compact && owner.hasPlainClassFacts(plugin)) {
                +irCall(details.method("plainClass")).apply {
                    arguments[0] = irGet(sink)
                    arguments[1] = ownerToken(owner)
                }
            } else for (operation in ClassOperation.fields) {
                val value = if (operation == ClassOperation.SEALED_SUBCLASSES && owner.modality != Modality.SEALED)
                    emptyListExpression()
                else members.lower(this, initializer, owner, null, operation, generic?.let { it::token })
                if (value != null) store(sink, operation, value)
            }
            val genericInner = owner.isInner && (owner.typeParameters.isNotEmpty() ||
                owner.parentClassOrNull?.let { it.typeParameters.isNotEmpty() || it.isInner } == true)
            if ((tokens != null && generic == null) || genericInner ||
                owner.kind !in setOf(ClassKind.CLASS, ClassKind.OBJECT, ClassKind.INTERFACE, ClassKind.ENUM_CLASS)) return@lambda
            if (owner.kind == ClassKind.CLASS && owner.modality in setOf(Modality.OPEN, Modality.FINAL)) {
                if (!separateConstructors) emitConstructors(initializer, sink, owner, generic)
            } else if (owner.kind != ClassKind.CLASS && owner.kind != ClassKind.ENUM_CLASS) {
                markComplete(sink, Completeness.PRIMARY or Completeness.CONSTRUCTORS)
            }
            if (owner.kind == ClassKind.ENUM_CLASS) emitEnumStatics(initializer, sink, owner)
            val functionsComplete = emitRows(initializer, sink, generic, "methods",
                owner.declarations.filterIsInstance<IrSimpleFunction>()) { enclosing, input, tokens, fn ->
                when {
                    fn.correspondingPropertySymbol != null || fn.dispatchReceiverParameter == null -> true
                    !canGenerateInvoker(fn) && !fn.isInheritedEnumMethod() -> false
                    fn.typeParameters.any { it.isReified } || fn.parameters.any { it.kind == IrParameterKind.Context } -> false
                    else -> emit(enclosing, input, fn, generic = tokens)
                }
            }
            val propertiesComplete = emitRows(initializer, sink, generic, "properties",
                owner.declarations.filterIsInstance<IrProperty>()) { enclosing, input, tokens, property ->
                emitProperty(enclosing, input, tokens, property)
            }
            val functions = if (functionsComplete) Completeness.FUNCTIONS else 0
            val properties = if (propertiesComplete) Completeness.PROPERTIES else 0
            markComplete(sink, functions or properties)
        }

    private fun IrBlockBodyBuilder.emitProperty(
        enclosing: IrSimpleFunction, sink: IrValueParameter, generic: GenericTokens?, property: IrProperty,
    ): Boolean {
        val getter = property.getter ?: return false
        if (getter.dispatchReceiverParameter == null) return true
        if (!canGenerateInvoker(getter) || getter.parameters.any { it.kind == IrParameterKind.Context }) return false
        if (property.isDelegated && (property.backingField == null || getter.parameters.size != 1)) return false
        if (getter.visibility != DescriptorVisibilities.PUBLIC && getter.parameters.size != 1) return false
        val setter = property.setter
        if (property.isVar && (setter == null || !canGenerateInvoker(setter) ||
                getter.parameters.size != 1 && setter.visibility != DescriptorVisibilities.PUBLIC)) return false
        val read = emit(enclosing, sink, getter, property, generic)
        return if (setter == null) read else emit(enclosing, sink, setter, property, generic) && read
    }

    /** Keep each registration method well below 64 KiB. Only a large table needs helper methods. */
    private fun <T> IrBlockBodyBuilder.emitRows(
        initializer: IrSimpleFunction, sink: IrValueParameter, generic: GenericTokens?, name: String, rows: List<T>,
        emit: IrBlockBodyBuilder.(IrSimpleFunction, IrValueParameter, GenericTokens?, T) -> Boolean,
    ): Boolean {
        var complete = true
        if (rows.size <= ROWS_PER_METHOD) {
            for (row in rows) if (!emit(initializer, sink, generic, row)) complete = false
            return complete
        }
        for ((index, group) in rows.chunked(ROWS_PER_METHOD).withIndex()) {
            val part = plugin.irFactory.buildFun {
                this.name = Name.identifier("$name$index")
                returnType = builtins.unitType
                visibility = DescriptorVisibilities.LOCAL
                origin = IrDeclarationOrigin.LOCAL_FUNCTION
            }.apply { parent = initializer }
            val input = part.addValueParameter("input", sink.type)
            part.body = DeclarationIrBuilder(plugin, part.symbol).irBlockBody {
                val tokens = generic?.inScope(this, input)
                for (row in group) if (!emit(part, input, tokens, row)) complete = false
            }
            +part
            +irCall(part).apply { arguments[0] = irGet(sink) }
        }
        return complete
    }

    private fun IrBlockBodyBuilder.emitEnumStatics(initializer: IrSimpleFunction, sink: IrValueParameter, owner: IrClass) {
        val functions = owner.declarations.filterIsInstance<IrSimpleFunction>().filter {
            it.dispatchReceiverParameter == null && it.name.asString() in setOf("values", "valueOf")
        }
        val entries = owner.declarations.filterIsInstance<IrProperty>().singleOrNull {
            it.getter?.dispatchReceiverParameter == null && it.name.asString() == "entries"
        } ?: return
        val getter = entries.getter ?: return
        if (functions.size != 2 || !functions.all { emit(initializer, sink, it) }) return
        if (emit(initializer, sink, getter, entries)) markComplete(sink, Completeness.STATICS)
    }

    /** Build the parameters before their bounds so F-bounded and mutually recursive types can refer to them. */
    private inner class GenericTokens(
        private val body: IrBlockBodyBuilder, private val sink: IrValueParameter, private val owner: IrClass?,
        private val method: IrSimpleFunction? = null,
    ) {
        fun inScope(body: IrBlockBodyBuilder, input: IrValueParameter) = GenericTokens(body, input, owner, method)

        private fun reference(type: IrClass) = IrClassReferenceImpl(body.startOffset, body.endOffset,
            builtins.kClassClass.starProjectedType, type.symbol, type.symbol.starProjectedType)

        private fun invoke(name: String, vararg args: IrExpression) = body.irCall(details.method(name)).apply {
            arguments[0] = body.irGet(sink)
            args.forEachIndexed { index, arg -> arguments[index + 1] = arg }
        }

        private fun array(name: String, elements: List<IrExpression>) =
            body.irVararg(requireNotNull(details.method(name).parameters.last().varargElementType), elements)

        private fun variance(value: Variance) = body.enumValue(details.method("declare").parameters.last().type,
            when (value) {
                Variance.IN_VARIANCE -> KVariance.IN
                Variance.OUT_VARIANCE -> KVariance.OUT
                Variance.INVARIANT -> KVariance.INVARIANT
            })

        fun declare(function: IrVariable? = null): Boolean = with(body) {
            val parameters = method?.typeParameters ?: requireNotNull(owner).typeParameters
            val offset = if (method == null) 0 else owner?.typeParameters?.size ?: 0
            val bounds = parameters.map { p -> p.superTypes.map { token(it) ?: return false } }
            for (p in parameters) {
                val container = if (function == null) reference(requireNotNull(owner)) else irGet(function)
                +invoke("declare", container, irString(p.name.asString()), variance(p.variance))
            }
            bounds.forEachIndexed { i, types -> +invoke("bounds", irInt(offset + i), array("bounds", types)) }
            true
        }

        fun token(type: IrType): IrExpression? = with(body) {
            val simple = type as? IrSimpleType ?: return null
            val nullable = irBoolean(simple.isMarkedNullable())
            when (val classifier = simple.classifier.owner) {
                is IrTypeParameter -> {
                    val index = when (classifier.parent) {
                        owner -> classifier.index
                        method -> (owner?.typeParameters?.size ?: 0) + classifier.index
                        else -> return null
                    }
                    invoke("parameterType", irInt(index), nullable)
                }
                is IrClass -> {
                    val projections = simple.arguments.map { arg ->
                        if (arg is IrTypeProjection) invoke("projection", variance(arg.variance), token(arg.type) ?: return null)
                        else invoke("projection", irNull(), irNull())
                    }
                    invoke("classType", reference(classifier), nullable, array("classType", projections))
                }
                else -> null
            }
        }
    }

    private fun IrBuilderWithScope.ownerToken(owner: IrClass) = IrClassReferenceImpl(
        startOffset, endOffset, builtins.kClassClass.starProjectedType, owner.symbol, owner.symbol.starProjectedType,
    )

    private fun IrBuilderWithScope.emptyListExpression() = irCall(symbols.emptyList, builtins.listClass.typeWith(builtins.anyType)).apply {
        typeArguments[0] = builtins.anyType
    }

    private fun IrBlockBodyBuilder.emitPlain(
        parent: IrSimpleFunction, sink: IrValueParameter, target: IrFunction, reference: IrExpression,
        flags: Int, defaults: DefaultArguments,
    ) {
        fun token(type: IrType?) = if (type == null) irNull() else irCall(typeOf).apply { typeArguments[0] = type }
        val invoke = invokers.generate(this, parent, target, defaults)
        +irCall(details.method("addPlain")).apply {
            arguments[0] = irGet(sink)
            arguments[1] = reference
            arguments[2] = irInt(flags)
            arguments[3] = token(target.returnType)
            arguments[4] = token(target.parameters.getOrNull(0)?.type)
            arguments[5] = token(target.parameters.getOrNull(1)?.type)
            arguments[6] = invoke
        }
        for (p in target.parameters) {
            +irCall(details.method("plainParameter")).apply {
                arguments[0] = irGet(sink)
                arguments[1] = parameterName(p)
                arguments[2] = irInt(p.modifierBits())
            }
        }
    }

    private fun IrBuilderWithScope.parameterName(p: IrValueParameter) =
        if (p.kind == IrParameterKind.Regular && !p.name.isSpecial) irString(p.name.asString()) else irNull()

    private fun IrBlockBodyBuilder.emit(
        parent: IrSimpleFunction, sink: IrValueParameter, target: IrFunction, property: IrProperty? = null,
        generic: GenericTokens? = null,
    ): Boolean {
        val defaults = target.analyzeDefaults()
        if (defaults == DefaultArguments.Unavailable) return false
        val inheritedEnum = target.isInheritedEnumMethod()
        val flags = if (inheritedEnum) FunctionModifiers.PROTECTED or FunctionModifiers.FINAL else target.modifierBits(property)
        val inheritedAny = target is IrSimpleFunction && target.isFakeOverride &&
            target.overriddenSymbols.singleOrNull()?.owner?.parentClassOrNull?.symbol == builtins.anyClass &&
            target.name.asString() in setOf("equals", "hashCode", "toString") && target.annotations.isEmpty()
        if (compact && inheritedAny && generic == null && !target.parentAsClass.isInner && target.hasStandardAnyParameters()) {
            +irCall(details.method("addAnyMethod")).apply {
                arguments[0] = irGet(sink)
                arguments[1] = ownerToken(target.parentAsClass)
                arguments[2] = irString(target.name.asString())
                arguments[3] = irInt(flags)
            }
            return true
        }
        val reference = if (inheritedAny || inheritedEnum) null else {
            shared?.emit(this, parent, target, property)
                ?: if (property == null) callable(plugin, parent, target)
                else members.property(this, parent, property) ?: return false
        }
        if (compact && generic == null && reference != null && target.hasPlainSignature(property)) {
            emitPlain(parent, sink, target, reference, flags, defaults)
            return true
        }
        val functionType = builtins.functionN(target.parameters.size)
            .typeWith(target.parameters.map { parameter ->
                if (parameter.kind == IrParameterKind.DispatchReceiver && target.isFakeOverride)
                    target.parentAsClass.defaultType else parameter.type
            } + target.returnType)
        val function = if (target is IrSimpleFunction && target.typeParameters.isNotEmpty())
            irTemporary(requireNotNull(reference)) else null
        val tokens = if (function == null) generic else GenericTokens(this, sink, target.parentClassOrNull, target as IrSimpleFunction)
        val signature = if (tokens == null) irCall(typeOf).apply { typeArguments[0] = functionType }
            else tokens.token(functionType) ?: return false
        if (function != null && tokens?.declare(function) != true) return false
        if (inheritedAny || inheritedEnum) {
            +irCall(details.method("addInheritedMethod")).apply {
                arguments[0] = irGet(sink)
                arguments[1] = irString(target.name.asString())
                arguments[2] = signature
                arguments[3] = irInt(flags)
            }
        } else {
            val annotations = members.annotations(this, parent, property ?: target)
            val invoke = invokers.generate(this, parent, target, defaults)
            +irCall(if (target.isSuspend) details.method("addSuspend") else add).apply {
                arguments[0] = irGet(sink)
                arguments[1] = if (function == null) requireNotNull(reference) else irGet(function)
                arguments[2] = signature
                arguments[3] = irInt(flags)
                arguments[4] = annotations ?: irNull()
                arguments[5] = invoke
            }
        }
        for (p in target.parameters) {
            val metadata = members.annotations(this, parent, p)
            +irCall(parameter).apply {
                arguments[0] = irGet(sink)
                arguments[1] = parameterName(p)
                arguments[2] = irInt(p.modifierBits())
                arguments[3] = metadata ?: irNull()
            }
        }
        if (property?.isDelegated == true && property.getter == target) {
            val field = requireNotNull(property.backingField)
            val read = lambda(plugin, parent, inputs, builtins.anyNType) { _, args ->
                val receiver = irCall(value.symbol, builtins.anyNType).apply {
                    arguments[0] = irGet(args)
                    arguments[1] = irInt(0)
                }
                +irReturn(irGetField(irAs(receiver, target.parentAsClass.symbol.starProjectedType), field,
                    field.type.eraseTypeParameters()))
            }
            +irCall(details.method("delegate")).apply {
                arguments[0] = irGet(sink)
                arguments[1] = read
            }
        }
        return true
    }
}
