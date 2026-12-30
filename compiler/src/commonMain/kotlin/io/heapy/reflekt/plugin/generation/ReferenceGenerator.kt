package io.heapy.reflekt.plugin.generation

import io.heapy.reflekt.plugin.symbols.CompilerSymbols
import io.heapy.reflekt.plugin.symbols.RuntimeFunctions
import io.heapy.reflekt.plugin.analysis.inheritedDeclaration
import io.heapy.reflekt.plugin.analysis.invocationTarget
import io.heapy.reflekt.plugin.analysis.isObjectReceiver
import io.heapy.reflekt.plugin.analysis.multifileFacade
import io.heapy.reflekt.plugin.analysis.readOnlyClass
import io.heapy.reflekt.plugin.analysis.reflectionParameters
import io.heapy.reflekt.plugin.analysis.slotType
import io.heapy.reflekt.plugin.analysis.staticOwner
import io.heapy.reflekt.plugin.analysis.unboxesValue
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.backend.common.lower.DeclarationIrBuilder
import org.jetbrains.kotlin.backend.jvm.unboxInlineClass
import org.jetbrains.kotlin.descriptors.DescriptorVisibilities
import org.jetbrains.kotlin.ir.builders.*
import org.jetbrains.kotlin.ir.builders.declarations.*
import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.expressions.*
import org.jetbrains.kotlin.ir.expressions.impl.IrCatchImpl
import org.jetbrains.kotlin.ir.expressions.impl.IrClassReferenceImpl
import org.jetbrains.kotlin.ir.expressions.impl.IrConstImpl
import org.jetbrains.kotlin.ir.expressions.impl.IrThrowImpl
import org.jetbrains.kotlin.ir.types.*
import org.jetbrains.kotlin.ir.util.*
import org.jetbrains.kotlin.ir.util.isNullable
import org.jetbrains.kotlin.name.Name

// The adapter lives outside the declaring class. Only its JVM invocation uses erased types.
// Metadata in MetadataGenerator retains the original type parameters and projections.
internal fun IrBuilderWithScope.adapterCall(target: IrFunction) =
    irCall(target.symbol, target.returnType.eraseTypeParameters()).apply {
        val parameters = if (target is IrConstructor) target.parentAsClass.typeParameters else target.typeParameters
        parameters.forEachIndexed { index, parameter ->
            typeArguments[index] = parameter.defaultType.eraseTypeParameters()
        }
    }

private fun IrType.widening() = when {
    !isPrimitiveType() -> null
    isInt() -> "intArgument"
    isLong() -> "longArgument"
    isFloat() -> "floatArgument"
    isDouble() -> "doubleArgument"
    isShort() -> "shortArgument"
    else -> null
}

// No Kotlin constructor or init block runs when a caller supplies an explicit null.
internal fun IrBuilderWithScope.valueClassZero(type: IrType, slot: IrType): IrExpression {
    val raw = type.unboxInlineClass().eraseTypeParameters()
    val zero = IrConstImpl.defaultValueForType(startOffset, endOffset, raw)
    return irImplicitCast(irReinterpretCast(zero, type), slot)
}

// JVM reflection accepts null for all reference slots. A Kotlin null check belongs to the target,
// after defaults are evaluated. Primitives require unboxing, with JVM widening where applicable.
internal fun IrBuilderWithScope.argument(
    value: IrExpression, type: IrType, symbols: CompilerSymbols, visible: IrType? = null,
): IrExpression {
    // An inherited T can expose a value class but still take Object. Box its zero for
    // that erased slot, keeping an explicitly supplied wrapper intact.
    val wrapper = if (visible?.classOrNull?.owner?.isValue == true) visible.eraseTypeParameters() else type
    if (!wrapper.isNullable() && wrapper.classOrNull?.owner?.isValue == true) return irBlock(resultType = type) {
        val slot = irTemporary(value)
        +irIfThenElse(type, irEqualsNull(irGet(slot)), valueClassZero(wrapper, type), irImplicitCast(irGet(slot), type))
    }
    val conversion = type.widening()
    if (conversion != null) {
        val links = symbols.links(scope.getLocalDeclarationParent())
        return irCall(links.conversion(conversion, type)).apply { arguments[0] = value }
    }
    return if (type.isPrimitiveType()) irAs(value, type) else irImplicitCast(value, type)
}

// Check the receiver first, then use JVM order for repeated unboxing conversions.
// Mixed failures can vary by VM. Constructor checks must stay inside NEW.
internal inline fun IrFunction.conversionOrder(checked: Boolean, convert: (Int, IrValueParameter) -> Unit) {
    if (!checked || this is IrConstructor) return parameters.forEachIndexed(convert)
    val first = if (parameters.firstOrNull()?.kind == IrParameterKind.DispatchReceiver) 1 else 0
    if (first == 1) convert(0, parameters[0])
    for (index in parameters.lastIndex downTo first) convert(index, parameters[index])
}

internal fun IrStatementsBuilder<*>.checkedArgument(
    source: IrValueDeclaration, target: IrValueParameter, symbols: CompilerSymbols,
    bridge: IrClass? = null, visible: IrType? = null,
): IrExpression {
    val type = target.slotType(bridge)
    val builtins = context.irBuiltIns
    // An inner constructor consumes its outer instance as a nullable JVM argument.
    // Full validates a static object's logical receiver with the other argument types.
    val receiver = target.kind == IrParameterKind.DispatchReceiver && target.parent !is IrConstructor
    if (receiver && !target.isObjectReceiver()) {
        +irCall(builtins.checkNotNullSymbol, builtins.anyType).apply {
            typeArguments[0] = builtins.anyType
            arguments[0] = irGet(source)
        }
    }
    if (type.widening() == null) {
        // The JVM checks the declared interface, even for an object implementing several arities.
        // Suspend functions carry an extra continuation and require no Kotlin marker at this boundary.
        val erased = when {
            type.isFunction() -> symbols.jvmFunction(type.classOrFail.owner.typeParameters.size - 1)
            type.isSuspendFunction() -> symbols.jvmFunction(type.classOrFail.owner.typeParameters.size)
            else -> builtins.readOnlyClass(type.classOrNull)
        }?.starProjectedType ?: type
        val accepted = if (receiver || erased.isPrimitiveType()) erased else erased.makeNullable()
        val reject = if (erased.isPrimitiveType()) irCall(symbols.links(scope.getLocalDeclarationParent()).rejectPrimitive).apply {
            arguments[0] = irGet(source)
        } else typeMismatch()
        +irIfThen(builtins.unitType, irNotIs(irGet(source), accepted), reject)
    }
    return irGet(irTemporary(argument(irGet(source), type, symbols, visible)))
}

/** The JVM backend lowers Owner::class.java to a class literal, without allocating a KClass. */
internal fun IrBuilderWithScope.prepareConstruction(ctor: IrConstructor, symbols: CompilerSymbols): IrExpression {
    val type = ctor.parentAsClass.symbol
    val token = IrClassReferenceImpl(
        startOffset, endOffset, context.irBuiltIns.kClassClass.typeWith(type.starProjectedType), type, type.starProjectedType,
    )
    val getter = symbols.javaClassGetter
    val owner = irCall(getter, getter.owner.returnType.classOrFail.typeWith(type.starProjectedType)).apply {
        typeArguments[0] = type.starProjectedType
        arguments[0] = token
    }
    return irCall(symbols.links(scope.getLocalDeclarationParent()).prepareConstruction).apply { arguments[0] = owner }
}

private fun IrBlockBodyBuilder.wrapperArgument(
    parameter: IrValueParameter, target: IrValueParameter, symbols: CompilerSymbols,
    checked: Boolean, widenNumbers: Boolean, bridge: IrClass?, visible: IrType?,
): IrExpression {
    if (checked) return checkedArgument(parameter, target, symbols, bridge, visible)
    val actual = irGet(parameter)
    val expected = target.slotType()
    return if (widenNumbers && parameter.type != expected) argument(actual, expected, symbols) else actual
}

private fun IrBuilderWithScope.typeMismatch() = irCall(context.irBuiltIns.illegalArgumentExceptionSymbol).apply {
    arguments[0] = irString("argument type mismatch")
}

// Full unboxes value arguments before entering either the reflective caller or NEW.
private fun IrBlockBodyBuilder.checkValueArguments(visible: IrFunction, inputs: List<IrValueParameter>) {
    for ((index, parameter) in visible.reflectionParameters.withIndex()) {
        if (!parameter.type.unboxesValue()) continue
        val bad = irNotIs(irGet(inputs[index]), parameter.type.eraseTypeParameters().makeNullable())
        +irIfThen(context.irBuiltIns.unitType, bad, typeMismatch())
    }
}

private fun IrBlockBodyBuilder.constructorArguments(
    call: IrFunctionAccessExpression, inputs: List<IrValueParameter>, symbols: CompilerSymbols, entered: IrVariable,
) {
    val parameters = call.symbol.owner.parameters
    // NEW must run before any conversion. Spill later slots while evaluating the first one.
    val later = parameters.drop(1).map { irTemporary(null, irType = it.slotType(), isMutable = true) }
    call.arguments[0] = irBlock(resultType = parameters.first().slotType()) {
        for (index in parameters.lastIndex downTo 1) {
            +irSet(later[index - 1], checkedArgument(inputs[index], parameters[index], symbols))
        }
        val first = checkedArgument(inputs.first(), parameters.first(), symbols)
        +irSet(entered, irTrue())
        +first
    }
    for ((index, value) in later.withIndex()) call.arguments[index + 1] = irGet(value)
}

private fun IrBlockBodyBuilder.prepareConstructorEntry(
    target: IrFunction, symbols: CompilerSymbols, checked: Boolean,
): IrVariable? {
    if (target !is IrConstructor) return null
    +prepareConstruction(target, symbols)
    return if (checked && target.parameters.isNotEmpty()) irTemporary(irFalse(), isMutable = true) else null
}

internal fun wrapper(
    plugin: IrPluginContext, parentFunction: IrDeclarationParent, visible: IrFunction,
    symbols: CompilerSymbols, checked: Boolean = false, widenNumbers: Boolean = true,
    target: IrFunction = if (checked) visible.invocationTarget() else visible,
) =
    plugin.irFactory.buildFun {
        name = Name.special("<anonymous>")
        isSuspend = target.isSuspend
        returnType = target.returnType.eraseTypeParameters()
        visibility = DescriptorVisibilities.LOCAL
        origin = IrDeclarationOrigin.LOCAL_FUNCTION_FOR_LAMBDA
    }.apply {
        parent = parentFunction
        for ((index, parameter) in target.reflectionParameters.withIndex()) {
            val type = parameter.slotType()
            val erased = checked || widenNumbers && type.widening() != null
            addValueParameter("arg$index", if (erased) plugin.irBuiltIns.anyNType else type)
        }
        body = DeclarationIrBuilder(plugin, symbol).irBlockBody {
            if (checked) {
                checkValueArguments(visible, parameters)
                prepareStaticArguments(target)
            }
            val entered = prepareConstructorEntry(target, symbols, checked)
            val bridge = symbols.dispatchBridge(plugin, visible, target)
            val call = adapterCall(target)
            if (entered != null) {
                constructorArguments(call, parameters, symbols, entered)
            } else {
                val offset = parameters.size - target.parameters.size
                target.conversionOrder(checked) { i, parameter ->
                    val logical = visible.parameters.getOrNull(i)?.type
                    call.arguments[i] = wrapperArgument(parameters[i + offset], parameter, symbols, checked, widenNumbers, bridge, logical)
                }
            }
            +irReturn(if (checked) invocationBoundary(this@apply, call, symbols.links(parentFunction), entered) else call)
        }
    }

/** A constructor starts its target body after the last validated slot. Other calls enter fully bound. */
internal fun IrBuilderWithScope.invocationBoundary(
    parent: IrDeclarationParent, call: IrFunctionAccessExpression, links: RuntimeFunctions,
    entered: IrVariable? = null,
): IrExpression {
    val failure = links.invocationFailure
    val error = buildVariable(parent, startOffset, endOffset, IrDeclarationOrigin.CATCH_PARAMETER,
        Name.identifier("failure"), failure.owner.parameters.first().type)
    val target = call.symbol.owner
    val owner = when (val declaration = (target as? IrSimpleFunction)?.staticOwner) {
        is IrFile -> context.fileOwner(declaration, IrDeclarationOrigin.IR_EXTERNAL_DECLARATION_STUB)
        is IrClass -> declaration
        else -> (target as? IrConstructor)?.parentAsClass
    }
    val mapped = irCall(failure).apply {
        arguments[0] = irGet(error)
        arguments[1] = owner?.let { ownerToken(it) } ?: irNull()
    }
    val cause = if (entered == null) mapped else irIfThenElse(error.type, irGet(entered), mapped,
        irCall(links.constructionFailure).apply { arguments[0] = irGet(error) })
    val report = IrThrowImpl(startOffset, endOffset, context.irBuiltIns.nothingType, cause)
    val body = if (target.isInline) inInitializedFile(target, call) else call
    return irTry(call.type, body, listOf(IrCatchImpl(startOffset, endOffset, error, report)), null)
}

// K2 chooses a package-private part for a source reference and its public facade for a binary one.
// Match the binary owner without changing the invocation. Keep private declarations in their own parts.
internal fun IrFunction.referenceTarget(plugin: IrPluginContext, unbound: Boolean = false): IrFunction {
    val source = parent
    val facade = source is IrFile && visibility == DescriptorVisibilities.PUBLIC && source.multifileFacade
    if (!facade && (!unbound || parameters.none { it.kind == IrParameterKind.Context })) return this
    val target = this
    // Removing context capture also removes the fake override. Keep the child
    // owner but use the descriptor of the method that actually exists.
    val physical = (target as? IrSimpleFunction)?.inheritedDeclaration() ?: target
    return plugin.irFactory.buildFun {
        updateFrom(target)
        name = target.name
        origin = IrDeclarationOrigin.IR_EXTERNAL_DECLARATION_STUB
        isFakeOverride = false
        returnType = physical.returnType.eraseTypeParameters()
    }.apply {
        parent = if (source is IrFile) plugin.fileOwner(source, IrDeclarationOrigin.FILE_CLASS) else source
        annotations = target.annotations
        copyTypeParametersFrom(target)
        copyParametersFrom(target)
        // Keep the accessor relationship so the backend computes getFoo and honors @get:JvmName.
        val property = (target as? IrSimpleFunction)?.correspondingPropertySymbol?.owner
        if (property?.getter === target) {
            val projected = plugin.irFactory.buildProperty {
                updateFrom(property)
                name = property.name
                origin = IrDeclarationOrigin.IR_EXTERNAL_DECLARATION_STUB
            }
            projected.parent = parent
            projected.getter = this
            correspondingPropertySymbol = projected.symbol
        }
        // K2 treats every context slot of a rich reference as captured. The index represents an unbound method.
        if (unbound) for ((index, parameter) in parameters.withIndex()) {
            if (parameter.kind == IrParameterKind.DispatchReceiver) continue
            if (physical !== target) parameter.type = physical.parameters[index].slotType()
            parameter.kind = IrParameterKind.Regular
        }
    }
}

internal fun IrProperty.referenceTarget(plugin: IrPluginContext): IrProperty {
    val method = getter ?: return this
    val projected = method.referenceTarget(plugin)
    if (method === projected) return this
    return requireNotNull((projected as IrSimpleFunction).correspondingPropertySymbol).owner
}

internal fun reflectedWrapper(
    plugin: IrPluginContext, parent: IrDeclarationParent, visible: IrFunction, target: IrFunction, symbols: CompilerSymbols,
) = wrapper(plugin, parent, visible, symbols, checked = true, target = target).apply {
    // The target symbol retains the Kotlin signature. Match FunctionN.invoke to avoid a bridge.
    returnType = plugin.irBuiltIns.anyNType
}

internal fun IrBuilderWithScope.callable(
    plugin: IrPluginContext, parentFunction: IrDeclarationParent, target: IrFunction, symbols: CompilerSymbols,
    checkedTarget: IrFunction? = null,
): IrExpression {
    val builtins = plugin.irBuiltIns
    val wrapper = if (checkedTarget == null) wrapper(plugin, parentFunction, target, symbols, widenNumbers = false)
        else reflectedWrapper(plugin, parentFunction, target, checkedTarget, symbols)
    val arity = wrapper.parameters.size
    return irRichFunctionReference(
        // Kotlin 2.4 folds KCallable.name from the invoke function of a rich reference.
        invokeFunction = wrapper.apply { name = target.name },
        superType = (if (wrapper.isSuspend) builtins.kSuspendFunctionN(arity) else builtins.kFunctionN(arity)).typeWith(wrapper.parameters.map { it.type } + wrapper.returnType),
        reflectionTargetSymbol = target.referenceTarget(plugin, unbound = true).symbol,
        overriddenFunctionSymbol = (if (wrapper.isSuspend) builtins.suspendFunctionN(arity) else builtins.functionN(arity)).selectSAMOverriddenFunction().symbol,
        captures = emptyList(),
        origin = null,
    )
}
