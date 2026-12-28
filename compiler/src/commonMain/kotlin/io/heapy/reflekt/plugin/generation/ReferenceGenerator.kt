package io.heapy.reflekt.plugin.generation

import io.heapy.reflekt.plugin.symbols.CompilerSymbols
import io.heapy.reflekt.plugin.analysis.isObjectReceiver
import io.heapy.reflekt.plugin.analysis.invocationTarget
import io.heapy.reflekt.plugin.analysis.multifileFacade
import io.heapy.reflekt.plugin.analysis.readOnlyClass
import io.heapy.reflekt.plugin.analysis.reflectionParameters
import io.heapy.reflekt.plugin.analysis.staticOwner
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
import org.jetbrains.kotlin.ir.symbols.IrSimpleFunctionSymbol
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

// The use of T & Any is non-null, but its JVM signature still follows the original upper bound.
// Widening and unboxing before the call would hide the null check inside the target.
internal fun IrValueParameter.slotType(bridge: IrClass? = null): IrType {
    if (bridge != null && kind == IrParameterKind.DispatchReceiver) return bridge.symbol.starProjectedType
    val erased = type.eraseTypeParameters()
    if (erased.isPrimitiveType() && (type as? IrSimpleType)?.nullability == SimpleTypeNullability.DEFINITELY_NOT_NULL) {
        val parameter = type.classifierOrNull?.owner as? IrTypeParameter
        if (parameter != null) return parameter.defaultType.eraseTypeParameters()
    }
    return erased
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

// JVM reflection accepts null for all reference slots. A Kotlin null check belongs to the target,
// after defaults are evaluated. Primitives require unboxing, with JVM widening where applicable.
internal fun IrBuilderWithScope.argument(value: IrExpression, type: IrType, symbols: CompilerSymbols): IrExpression {
    // Full passes the JVM zero of an unboxed value class for an explicit null. No constructor runs.
    if (!type.isNullable() && type.classOrNull?.owner?.isValue == true) return irBlock(resultType = type) {
        val slot = irTemporary(value)
        val raw = type.unboxInlineClass().eraseTypeParameters()
        val zero = IrConstImpl.defaultValueForType(startOffset, endOffset, raw)
        +irIfThenElse(type, irEqualsNull(irGet(slot)), irReinterpretCast(zero, type), irImplicitCast(irGet(slot), type))
    }
    val conversion = type.widening()
    if (conversion != null) return irCall(symbols.helper(conversion)).apply { arguments[0] = value }
    return if (type.isPrimitiveType()) irAs(value, type) else irImplicitCast(value, type)
}

internal fun IrStatementsBuilder<*>.checkedArgument(
    source: IrValueDeclaration, target: IrValueParameter, symbols: CompilerSymbols,
    bridge: IrClass? = null,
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
        val reject = irCall(builtins.illegalArgumentExceptionSymbol).apply {
            arguments[0] = irString("argument type mismatch")
        }
        +irIfThen(builtins.unitType, irNotIs(irGet(source), accepted), reject)
    }
    return irGet(irTemporary(argument(irGet(source), type, symbols)))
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
    return irCall(symbols.helper("prepareConstruction")).apply { arguments[0] = owner }
}

private fun IrBlockBodyBuilder.wrapperArgument(
    parameter: IrValueParameter, target: IrValueParameter, symbols: CompilerSymbols,
    checked: Boolean, widenNumbers: Boolean, bridge: IrClass?, entered: IrVariable?, last: Boolean,
): IrExpression {
    if (entered != null) return irBlock(resultType = target.slotType(bridge)) {
        // Keep validation after NEW. Only exceptions from the target body are wrapped.
        val argument = checkedArgument(parameter, target, symbols, bridge)
        if (last) +irSet(entered, irTrue())
        +argument
    }
    if (checked) return checkedArgument(parameter, target, symbols, bridge)
    val actual = irGet(parameter)
    val expected = target.slotType()
    return if (widenNumbers && parameter.type != expected) argument(actual, expected, symbols) else actual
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
    symbols: CompilerSymbols, failure: IrSimpleFunctionSymbol? = null, widenNumbers: Boolean = true,
    target: IrFunction = if (failure == null) visible else visible.invocationTarget(),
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
            val erased = failure != null || widenNumbers && type.widening() != null
            addValueParameter("arg$index", if (erased) plugin.irBuiltIns.anyNType else type)
        }
        body = DeclarationIrBuilder(plugin, symbol).irBlockBody {
            if (failure != null) prepareStaticArguments(target)
            val entered = prepareConstructorEntry(target, symbols, failure != null)
            val bridge = symbols.dispatchBridge(plugin, visible, target)
            val call = adapterCall(target).apply {
                val offset = parameters.size - target.parameters.size
                for (i in target.parameters.indices) {
                    arguments[i] = wrapperArgument(
                        parameters[i + offset], target.parameters[i], symbols, failure != null,
                        widenNumbers, bridge, entered, i == target.parameters.lastIndex,
                    )
                }
            }
            +irReturn(if (failure == null) call else invocationBoundary(this@apply, call, failure, entered))
        }
    }

/** A constructor starts its target body after the last validated slot. Other calls enter fully bound. */
internal fun IrBuilderWithScope.invocationBoundary(
    parent: IrDeclarationParent, call: IrFunctionAccessExpression, failure: IrSimpleFunctionSymbol,
    entered: IrVariable? = null,
): IrExpression {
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
    val cause = if (entered == null) mapped else irIfThenElse(error.type, irGet(entered), mapped, irGet(error))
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
    return plugin.irFactory.buildFun {
        updateFrom(target)
        name = target.name
        origin = IrDeclarationOrigin.IR_EXTERNAL_DECLARATION_STUB
        isFakeOverride = false
        returnType = target.returnType.eraseTypeParameters()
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
        if (unbound) for (parameter in parameters) {
            if (parameter.kind != IrParameterKind.DispatchReceiver) parameter.kind = IrParameterKind.Regular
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
) = wrapper(plugin, parent, visible, symbols, symbols.helper("invocationFailure"), target = target).apply {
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
