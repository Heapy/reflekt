package io.heapy.reflekt.plugin.generation

import io.heapy.reflekt.plugin.symbols.CompilerSymbols
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.backend.common.lower.DeclarationIrBuilder
import org.jetbrains.kotlin.backend.jvm.InlineClassAbi
import org.jetbrains.kotlin.backend.jvm.hasMangledReturnType
import org.jetbrains.kotlin.backend.jvm.ir.getJvmNameFromAnnotation
import org.jetbrains.kotlin.backend.jvm.lower.getFileClassInfo
import org.jetbrains.kotlin.descriptors.DescriptorVisibilities
import org.jetbrains.kotlin.ir.builders.*
import org.jetbrains.kotlin.ir.builders.declarations.*
import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.types.*
import org.jetbrains.kotlin.ir.util.*
import org.jetbrains.kotlin.ir.util.isNullable
import org.jetbrains.kotlin.name.Name

/** Project the existing JVM method without emitting a new declaration. A suspend lambda replaces the
 * supplied continuation and Kotlin's tail-call debug instrumentation rejects a raw null completion. */
internal class SuspendViews(
    private val plugin: IrPluginContext, private val completion: IrType, private val symbols: CompilerSymbols,
) {
    private val mangledView = IrDeclarationOriginImpl("REFLEKT_SUSPEND_VIEW", isSynthetic = true)
    private val facades = mutableMapOf<IrFile, IrClass>()
    private val views = mutableMapOf<IrFunction, IrSimpleFunction>()

    fun project(target: IrFunction): IrFunction {
        if (!target.isSuspend) return target
        return views.getOrPut(target) {
            val source = target.parent
            plugin.irFactory.buildFun {
                updateFrom(target)
                // Projecting to Any? erases the return contribution to the member's JVM name.
                // Keep the original suffix and prevent the backend from mangling arguments a second time.
                val mangle = source is IrClass && target.hasMangledReturnType && target.getJvmNameFromAnnotation() == null
                name = if (mangle) {
                    InlineClassAbi.mangledNameFor(target, mangleReturnTypes = true, useOldMangleRules = false)
                } else target.name
                origin = if (mangle) mangledView else IrDeclarationOrigin.IR_EXTERNAL_DECLARATION_STUB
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

    // K2 boxes a primitive-backed result and any override whose ancestors require a boxed slot.
    // For reference-backed values only the immediate result is raw. The continuation already gets the box.
    fun result(builder: IrBuilderWithScope, target: IrSimpleFunction, call: IrExpression): IrExpression {
        val type = target.returnType
        val underlying = InlineClassAbi.unboxType(type) ?: return call
        if (underlying.isPrimitiveType()) return call
        val boxedOverride = target.allOverridden().any {
            it.returnType.classOrNull != type.classOrNull || InlineClassAbi.unboxType(it.returnType) == null
        }
        if (boxedOverride) return call
        val any = plugin.irBuiltIns.anyNType
        return builder.irBlock(resultType = any) {
            val value = irTemporary(call)
            val raw = irAs(irGet(value), underlying.eraseTypeParameters())
            val boxed = irReinterpretCast(raw, type.makeNotNull().eraseTypeParameters())
            val result = if (type.isNullable()) irIfThenElse(any, irEqualsNull(irGet(value)), irNull(), boxed) else boxed
            +irIfThenElse(any, irEqeqeq(irGet(value), irCall(symbols.coroutineSuspended)), irGet(value), result)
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
