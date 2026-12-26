package io.heapy.reflekt.plugin.generation

import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.backend.common.lower.DeclarationIrBuilder
import org.jetbrains.kotlin.descriptors.DescriptorVisibilities
import org.jetbrains.kotlin.ir.builders.*
import org.jetbrains.kotlin.ir.builders.declarations.*
import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.expressions.*
import org.jetbrains.kotlin.ir.types.*
import org.jetbrains.kotlin.ir.util.*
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

internal fun wrapper(plugin: IrPluginContext, parentFunction: IrDeclarationParent, target: IrFunction) =
    plugin.irFactory.buildFun {
        name = Name.special("<anonymous>")
        isSuspend = target.isSuspend
        returnType = target.returnType.eraseTypeParameters()
        visibility = DescriptorVisibilities.LOCAL
        origin = IrDeclarationOrigin.LOCAL_FUNCTION_FOR_LAMBDA
    }.apply {
        parent = parentFunction
        for ((index, parameter) in target.parameters.withIndex()) addValueParameter("arg$index", parameter.type.eraseTypeParameters())
        body = DeclarationIrBuilder(plugin, symbol).irBlockBody {
            +irReturn(adapterCall(target).apply {
                for ((i, parameter) in parameters.withIndex()) arguments[i] = irGet(parameter)
            })
        }
    }

internal fun IrBuilderWithScope.callable(plugin: IrPluginContext, parentFunction: IrDeclarationParent, target: IrFunction): IrExpression {
    val builtins = plugin.irBuiltIns
    val wrapper = wrapper(plugin, parentFunction, target)
    val arity = target.parameters.size
    return irRichFunctionReference(
        invokeFunction = wrapper,
        superType = (if (target.isSuspend) builtins.kSuspendFunctionN(arity) else builtins.kFunctionN(arity)).typeWith(wrapper.parameters.map { it.type } + wrapper.returnType),
        reflectionTargetSymbol = target.symbol,
        overriddenFunctionSymbol = (if (target.isSuspend) builtins.suspendFunctionN(arity) else builtins.functionN(arity)).selectSAMOverriddenFunction().symbol,
        captures = emptyList(),
        origin = null,
    )
}
