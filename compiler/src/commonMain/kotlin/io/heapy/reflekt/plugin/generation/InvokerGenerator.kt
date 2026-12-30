package io.heapy.reflekt.plugin.generation

import io.heapy.reflekt.plugin.symbols.CompilerSymbols
import io.heapy.reflekt.plugin.analysis.DefaultArguments
import io.heapy.reflekt.plugin.analysis.implicitDispatchReceiver
import io.heapy.reflekt.plugin.analysis.invocationTarget
import io.heapy.reflekt.plugin.analysis.isObjectReceiver
import io.heapy.reflekt.plugin.analysis.slotType
import io.heapy.reflekt.plugin.analysis.unboxesValue
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.backend.common.lower.DeclarationIrBuilder
import org.jetbrains.kotlin.descriptors.DescriptorVisibilities
import org.jetbrains.kotlin.ir.builders.*
import org.jetbrains.kotlin.ir.builders.declarations.addValueParameter
import org.jetbrains.kotlin.ir.builders.declarations.buildFun
import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.expressions.*
import org.jetbrains.kotlin.ir.expressions.impl.IrFunctionExpressionImpl
import org.jetbrains.kotlin.ir.expressions.impl.IrVarargImpl
import org.jetbrains.kotlin.ir.types.*
import org.jetbrains.kotlin.ir.util.*
import org.jetbrains.kotlin.ir.util.isNullable
import org.jetbrains.kotlin.ir.visitors.IrElementTransformerVoid
import org.jetbrains.kotlin.name.Name

internal enum class InvokerKind { ARRAY, CHECKED, PAIR }

internal class InvokerGenerator(
    private val plugin: IrPluginContext,
    private val symbols: CompilerSymbols,
    private val inputs: IrType,
) {
    private val builtins = plugin.irBuiltIns
    private val value = symbols.arrayGet
    private val receivers = OuterReceivers(plugin)
    private val completion get() = symbols.completion
    private val views by lazy { SuspendViews(plugin, completion, symbols) }

    fun kind(target: IrFunction, defaults: DefaultArguments, shared: Boolean): InvokerKind = when {
        defaults != DefaultArguments.Local -> InvokerKind.ARRAY
        shared && target.parameters.size == 2 -> InvokerKind.PAIR
        target is IrSimpleFunction && !target.isSuspend && !target.isFakeOverride &&
            target.implicitDispatchReceiver == null && target.parameters.none { it.hasDefaultValue() } -> InvokerKind.CHECKED
        else -> InvokerKind.ARRAY
    }

    fun generate(
        builder: IrBuilderWithScope, parent: IrSimpleFunction, target: IrFunction, defaults: DefaultArguments,
        kind: InvokerKind,
    ): IrExpression {
        if (kind == InvokerKind.PAIR || kind == InvokerKind.CHECKED && target.parameters.size == 3)
            return builder.scalarInvoker(parent, target, kind)
        if (kind == InvokerKind.CHECKED) return builder.lambda(plugin, parent, inputs, builtins.anyNType) { wrapper, args ->
            checkedCall(target, wrapper, args)
        }
        if (target.isSuspend && target.visibility == DescriptorVisibilities.PRIVATE) {
            val view = views.privateInvoker(target.parentAsClass, inputs) { wrapper, args -> localCall(target, wrapper, args) }
            return builder.callable(plugin, parent, view, symbols)
        }
        val actual = target.invocationTarget()
        val bridge = symbols.dispatchBridge(plugin, target, actual)
        return builder.lambda(plugin, parent, inputs, builtins.anyNType) { wrapper, args ->
            when (defaults) {
                DefaultArguments.Local -> localCall(target, wrapper, args, bridge)
                is DefaultArguments.KotlinDispatch -> {
                    val defaultTarget = if (target.isSuspend) views.project(defaults.declaration) else actual
                    val call = kotlinCall(target, projected(actual), args, defaults.slots, defaultTarget, bridge = bridge)
                    +irReturn(suspendResult(actual, call))
                }
                is DefaultArguments.Inherited -> {
                    val missing = defaults.slots.map { missing(slot(args, it)) }.reduce { left, right ->
                        irIfThenElse(builtins.booleanType, left, irTrue(), right)
                    }
                    val inheritedCall = irCall(symbols.links(parent).inherited).apply {
                        arguments[0] = callable(plugin, wrapper, defaults.declaration, symbols)
                        arguments[1] = inheritedArguments(target, defaults.declaration, args)
                        arguments[2] = if (target.isSuspend) continuation(args, target) else irNull()
                    }
                    val direct = kotlinCall(target, projected(actual), args, emptyList(), bridge = bridge)
                    +irReturn(irIfThenElse(builtins.anyNType, missing, inheritedCall, suspendResult(actual, direct)))
                }
            }
        }
    }

    // Use the same body for the scalar entry and the binder's array bridge.
    private fun IrBuilderWithScope.scalarInvoker(
        parent: IrSimpleFunction, target: IrFunction, kind: InvokerKind,
    ): IrExpression {
        val links = symbols.links(parent)
        val type = (if (kind == InvokerKind.PAIR) links.pairInvoker else links.tripleInvoker).defaultType
        val slot = builtins.anyNType
        val fn = plugin.irFactory.buildFun {
            name = Name.special("<anonymous>")
            returnType = slot
            visibility = DescriptorVisibilities.LOCAL
            origin = IrDeclarationOrigin.LOCAL_FUNCTION_FOR_LAMBDA
        }.apply {
            this.parent = parent
            addValueParameter("first", slot)
            addValueParameter("second", slot)
            if (kind == InvokerKind.CHECKED) addValueParameter("third", slot)
            body = DeclarationIrBuilder(plugin, symbol).irBlockBody {
                if (kind == InvokerKind.CHECKED) checkedCall(target, this@apply, null)
                else {
                    val actual = target.invocationTarget()
                    localCall(target, this@apply, null, symbols.dispatchBridge(plugin, target, actual))
                }
            }
        }
        val arity = fn.parameters.size
        val signature = builtins.functionN(arity).typeWith(List(arity + 1) { slot })
        val lambda = IrFunctionExpressionImpl(startOffset, endOffset, signature, fn, IrStatementOrigin.LAMBDA)
        return typeOperator(type, lambda, IrTypeOperator.SAM_CONVERSION, type)
    }

    private fun IrBuilderWithScope.suspendResult(target: IrFunction, call: IrExpression) =
        if (target is IrSimpleFunction && target.isSuspend) views.result(this, target, call) else call

    fun projected(target: IrFunction) = if (target.isSuspend) views.project(target) else target

    private fun IrBuilderWithScope.continuation(args: IrValueParameter, target: IrFunction) =
        irImplicitCast(slot(args, target.parameters.size), completion)

    private fun IrBuilderWithScope.slot(args: IrValueParameter, index: Int) = irCall(value.symbol, builtins.anyNType).apply {
        arguments[0] = irGet(args)
        arguments[1] = irInt(index)
    }

    private fun IrBuilderWithScope.missing(input: IrExpression): IrExpression =
        irCall(symbols.links(scope.getLocalDeclarationParent()).omitted).apply { arguments[0] = input }

    // Wide defaults run in the parent's binder, where the original T no longer carries
    // the child's value class. Preserve omission markers and the trailing continuation.
    private fun IrBuilderWithScope.inheritedArguments(
        visible: IrFunction, parent: IrFunction, args: IrValueParameter,
    ): IrExpression {
        val projected = visible.parameters.indices.filter { index ->
            val type = visible.parameters[index].type
            type.classOrNull != parent.parameters[index].type.classOrNull && type.unboxesValue() && !type.isNullable()
        }
        if (projected.isEmpty()) return irGet(args)
        val count = visible.parameters.size + if (visible.isSuspend) 1 else 0
        val values = List(count) { index ->
            val value = slot(args, index)
            if (index in projected) argument(value, builtins.anyNType, symbols, visible.parameters[index].type) else value
        }
        return IrVarargImpl(startOffset, endOffset, inputs, builtins.anyNType, values)
    }

    /** Leave absent arguments empty so Kotlin generates its own default dispatch in declaration order. */
    private fun IrBuilderWithScope.kotlinCall(
        visible: IrFunction, target: IrFunction, args: IrValueParameter, slots: List<Int>, defaultTarget: IrFunction = target,
        depth: Int = 0, mask: Int = 0, bridge: IrClass? = null,
    ): IrExpression {
        if (depth < slots.size) return irIfThenElse(
            target.returnType.eraseTypeParameters(), missing(slot(args, slots[depth])),
            kotlinCall(visible, defaultTarget, args, slots, defaultTarget, depth + 1, mask or (1 shl depth)),
            kotlinCall(visible, target, args, slots, defaultTarget, depth + 1, mask, bridge),
        )
        return adapterCall(target).apply {
            for ((i, parameter) in target.parameters.withIndex()) {
                val slot = slots.indexOf(i)
                if (slot >= 0 && mask and (1 shl slot) != 0) continue
                val type = parameter.slotType(bridge)
                // An implicit cast here is erased to the interface by the JVM backend.
                // Only a fully supplied call goes through the class forwarding method.
                val supplied = if (bridge != null && parameter.kind == IrParameterKind.DispatchReceiver)
                    irAs(slot(args, i), type)
                else argument(slot(args, i), type, symbols, visible.parameters.getOrNull(i)?.type)
                val element = parameter.varargElementType
                arguments[i] = if (element == null || slot >= 0) supplied else irIfThenElse(
                    type, missing(slot(args, i)), IrVarargImpl(startOffset, endOffset, type, element.eraseTypeParameters(), emptyList()), supplied,
                )
            }
        }
    }

    // Each caller-owned slot is read once before entering user code. No receiver or argument
    // is re-read from the array to decide whether to wrap an exception from the target.
    private fun IrBlockBodyBuilder.checkedCall(target: IrFunction, wrapper: IrSimpleFunction, args: IrValueParameter?) {
        val read = argumentReader(target, wrapper, args)
        val inputs = target.parameters.indices.map { irTemporary(read(it)) }
        val call = adapterCall(target)
        target.conversionOrder(checked = true) { i, parameter ->
            val input = inputs[i]
            val element = parameter.varargElementType
            val actual = if (element == null) input else irTemporary(irIfThenElse(
                builtins.anyNType, missing(irGet(input)),
                IrVarargImpl(startOffset, endOffset, parameter.slotType(), element.eraseTypeParameters(), emptyList()), irGet(input),
            ))
            call.arguments[i] = checkedArgument(actual, parameter, symbols)
        }
        +irReturn(invocationBoundary(wrapper, call, symbols.links(wrapper)))
    }

    private fun IrBlockBodyBuilder.argumentReader(
        target: IrFunction, wrapper: IrSimpleFunction, args: IrValueParameter?,
    ): (Int) -> IrExpression {
        if (target !is IrConstructor && args != null) return { slot(args, it) }
        // A constructor's class initializer can change the Java caller's array. Capture raw slots
        // before either ART preparation or JVM new. Conversions and defaults still belong after new.
        val raw = if (args == null) wrapper.parameters else target.parameters.indices.map { irTemporary(slot(args, it)) }
        if (target is IrConstructor) +prepareConstruction(target, symbols)
        return { irGet(raw[it]) }
    }

    private fun IrBlockBodyBuilder.localCall(
        visible: IrFunction, wrapper: IrSimpleFunction, args: IrValueParameter?, bridge: IrClass? = null,
    ) {
        val target = visible.invocationTarget()
        val read = argumentReader(target, wrapper, args)
        val locals = mutableMapOf<IrValueDeclaration, IrVariable>()
        val call = adapterCall(projected(target))
        val receiver = target.implicitDispatchReceiver
        val offset = if (receiver == null) 0 else {
            +irAs(read(0), receiver.type.eraseTypeParameters())
            1
        }
        for ((i, p) in target.parameters.withIndex()) {
            val erased = p.slotType(bridge)
            val input = read(i + offset)
            val supplied = if (p.isObjectReceiver()) irAs(input, erased)
                else argument(input, erased, symbols, visible.parameters[i].type)
            // Default expressions may read the receiver and earlier arguments. Evaluate them once, in order.
            var maySpill = false
            val default = p.defaultValue?.expression?.deepCopyWithSymbols(wrapper)?.transform(
                object : IrElementTransformerVoid() {
                    override fun visitTry(aTry: IrTry): IrExpression {
                        maySpill = true
                        return super.visitTry(aTry)
                    }
                    override fun visitCall(expression: IrCall): IrExpression {
                        if (expression.symbol.owner.isInline) maySpill = true
                        return super.visitCall(expression)
                    }
                    override fun visitGetValue(expression: IrGetValue): IrExpression =
                        locals[expression.symbol.owner]?.let { irGet(it) }
                            ?: receivers.remap(this@localCall, target, locals, expression)
                }, null
            ) ?: p.varargElementType?.let { IrVarargImpl(startOffset, endOffset, erased, it.eraseTypeParameters(), emptyList()) }
            if (target.typeParameters.isNotEmpty() || target.parentClassOrNull?.typeParameters?.isNotEmpty() == true) {
                default?.remapTypes(object : AbstractTypeRemapper() {
                    override fun remapTypeOrNull(type: IrType) = type.eraseTypeParameters()
                })
            }
            // The JVM backend hoists try/catch expressions out of a constructor call, ahead of new.
            val fallback = when {
                default == null -> null
                target is IrConstructor && maySpill -> isolateDefault(wrapper, i, erased, default)
                p.defaultValue != null -> inInitializedFile(target, default)
                else -> default
            }
            val argument = if (fallback == null) supplied
                else irIfThenElse(erased, missing(read(i + offset)), fallback, supplied)
            if (target is IrConstructor) {
                // A JVM new initializes the owner before evaluating defaults. Keep each slot available
                // to later defaults, but initialize it inside the corresponding constructor argument.
                val slot = scope.createTemporaryVariableDeclaration(
                    argument.type, "argument", startOffset = startOffset, endOffset = endOffset,
                )
                +slot
                locals[p] = slot
                call.arguments[i] = irBlock {
                    +irSet(slot, argument)
                    +irGet(slot)
                }
            } else {
                val slot = irTemporary(argument)
                locals[p] = slot
                call.arguments[i] = irGet(slot)
            }
        }
        if (target.isSuspend) call.arguments[target.parameters.size] = continuation(checkNotNull(args), target)
        +irReturn(suspendResult(target, if (target.isInline) inInitializedFile(target, call) else call))
    }

    private fun IrBlockBodyBuilder.isolateDefault(
        wrapper: IrSimpleFunction, index: Int, type: IrType, expression: IrExpression,
    ): IrExpression {
        val helper = plugin.irFactory.buildFun {
            name = Name.identifier("default$index")
            visibility = DescriptorVisibilities.LOCAL
            returnType = type
        }.apply {
            parent = wrapper
            expression.patchDeclarationParents(this)
            body = DeclarationIrBuilder(plugin, symbol).irBlockBody { +irReturn(expression) }
        }
        +helper
        return irCall(helper)
    }
}
