package io.heapy.reflekt.plugin.generation

import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.backend.common.lower.DeclarationIrBuilder
import org.jetbrains.kotlin.backend.jvm.ir.getJvmNameFromAnnotation
import org.jetbrains.kotlin.descriptors.DescriptorVisibilities
import org.jetbrains.kotlin.ir.builders.*
import org.jetbrains.kotlin.ir.builders.declarations.addFunction
import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.expressions.IrGetValue
import org.jetbrains.kotlin.ir.util.*

/** Rebind this@Outer inside a copied default, including defaults containing local lambdas. */
internal class OuterReceivers(private val plugin: IrPluginContext) {
    private val accessors = mutableMapOf<IrClass, IrSimpleFunction>()

    fun remap(
        builder: IrBuilderWithScope, target: IrFunction, locals: Map<IrValueDeclaration, IrVariable>, read: IrGetValue,
    ): IrExpression {
        val inner = target.parentClassOrNull?.takeIf { it.isInner } ?: return read
        val outer = inner.parentAsClass
        if (read.symbol.owner !== outer.thisReceiver) return read
        val receiver = builder.irGet(locals.getValue(requireNotNull(target.dispatchReceiverParameter)))
        if (target is IrConstructor) return receiver
        val accessor = accessors.getOrPut(inner) { createAccessor(inner, outer) }
        return builder.irCall(accessor).apply { arguments[0] = receiver }
    }

    // Let the Kotlin backend resolve the lexical receiver within its declaring inner class.
    private fun createAccessor(inner: IrClass, outer: IrClass): IrSimpleFunction {
        val names = buildSet {
            for (declaration in inner.declarations) when (declaration) {
                is IrSimpleFunction -> add(declaration.getJvmNameFromAnnotation() ?: declaration.name.asString())
                is IrProperty -> declaration.getter?.getJvmNameFromAnnotation()?.let(::add)
            }
        }
        val name = generateSequence("\$reflekt\$outer") { it + "_" }.first { it !in names && "access\$$it" !in names }
        return inner.addFunction(name, outer.defaultType, visibility = DescriptorVisibilities.PRIVATE,
            origin = IrDeclarationOriginImpl("REFLEKT_OUTER_RECEIVER", isSynthetic = true)).apply {
            body = DeclarationIrBuilder(plugin, symbol).irBlockBody {
                +irReturn(irGet(requireNotNull(outer.thisReceiver)))
            }
        }
    }
}
