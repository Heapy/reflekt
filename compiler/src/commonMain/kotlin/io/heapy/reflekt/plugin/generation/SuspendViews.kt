package io.heapy.reflekt.plugin.generation

import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.backend.common.lower.DeclarationIrBuilder
import org.jetbrains.kotlin.backend.jvm.ir.getJvmNameFromAnnotation
import org.jetbrains.kotlin.backend.jvm.lower.getFileClassInfo
import org.jetbrains.kotlin.descriptors.DescriptorVisibilities
import org.jetbrains.kotlin.ir.builders.*
import org.jetbrains.kotlin.ir.builders.declarations.*
import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.types.IrType
import org.jetbrains.kotlin.ir.util.*
import org.jetbrains.kotlin.name.Name

/** Project the existing JVM method without emitting a new declaration. A suspend lambda replaces the
 * supplied continuation and Kotlin's tail-call debug instrumentation rejects a raw null completion. */
internal class SuspendViews(private val plugin: IrPluginContext, private val completion: IrType) {
    private val facades = mutableMapOf<IrFile, IrClass>()
    private val views = mutableMapOf<IrFunction, IrSimpleFunction>()

    fun project(target: IrFunction): IrFunction {
        if (!target.isSuspend) return target
        return views.getOrPut(target) {
            val source = target.parent
            plugin.irFactory.buildFun {
                updateFrom(target)
                name = target.name
                origin = IrDeclarationOrigin.IR_EXTERNAL_DECLARATION_STUB
                isSuspend = false
                isInline = false
                isFakeOverride = false
                returnType = plugin.irBuiltIns.anyNType
            }.apply {
                parent = if (source is IrFile) facades.getOrPut(source) { plugin.fileOwner(source, IrDeclarationOrigin.IR_EXTERNAL_DECLARATION_STUB) } else source
                annotations = target.annotations
                copyTypeParametersFrom(target)
                copyParametersFrom(target)
                addValueParameter("continuation", completion)
            }
        }
    }

    // A reference to the original private method already needs a Kotlin synthetic accessor.
    // Invoke its JVM projection inside the owner so the backend never emits a second accessor with that signature.
    fun privateInvoker(
        owner: IrClass, inputs: IrType, body: IrBlockBodyBuilder.(IrSimpleFunction, IrValueParameter) -> Unit,
    ): IrSimpleFunction {
        val existing = owner.functions.map { it.getJvmNameFromAnnotation() ?: it.name.asString() }.toSet()
        val stem = "\$reflekt\$suspend\$" + owner.declarations.size
        val unique = generateSequence(stem) { it + "_" }.first { it !in existing && "access\$$it" !in existing }
        return plugin.irFactory.buildFun {
            name = Name.identifier(unique)
            returnType = plugin.irBuiltIns.anyNType
            visibility = DescriptorVisibilities.PRIVATE
            origin = IrDeclarationOriginImpl("REFLEKT_SUSPEND", isSynthetic = true)
        }.apply {
            parent = owner
            owner.declarations += this
            val args = addValueParameter("input", inputs)
            this.body = DeclarationIrBuilder(plugin, symbol).irBlockBody { body(this@apply, args) }
        }
    }
}

internal fun IrGeneratorContext.fileOwner(file: IrFile, origin: IrDeclarationOrigin) = irFactory.buildClass {
    val info = file.getFileClassInfo()
    name = (if (origin == IrDeclarationOrigin.FILE_CLASS) info.facadeClassFqName else info.fileClassFqName).shortName()
    this.origin = origin
}.apply {
    parent = file
    createThisReceiverParameter()
}
