package io.heapy.reflekt.plugin.generation

import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.backend.common.lower.DeclarationIrBuilder
import org.jetbrains.kotlin.ir.builders.*
import org.jetbrains.kotlin.ir.builders.declarations.*
import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.types.typeWith
import org.jetbrains.kotlin.ir.util.*
import org.jetbrains.kotlin.name.Name

/** Emit in the declaring file, even if only a future incremental round will compile a query.
 * A separate holder avoids running the annotated class's initializer on a metadata read. */
internal class AnnotationAccessors(
    private val plugin: IrPluginContext, private val members: MemberGenerator, owners: List<IrClass>,
) {
    private val origin = IrDeclarationOriginImpl("REFLEKT_ANNOTATIONS", isSynthetic = true)
    private val readers = owners.associateWithTo(mutableMapOf(), ::build)

    fun reader(owner: IrClass, fromBinary: Boolean): IrSimpleFunction? =
        if (fromBinary) readers.getOrPut(owner) { build(owner) } else readers[owner]

    private fun build(owner: IrClass): IrSimpleFunction? {
        val file = owner.fileOrNull
        val id = owner.fqNameWhenAvailable?.asString() ?: return null
        val suffix = generatedSuffix(id)
        val holder = plugin.irFactory.buildClass {
            name = Name.identifier("ReflektAnnotations_$suffix")
            origin = if (file == null) IrDeclarationOrigin.IR_EXTERNAL_DECLARATION_STUB else this@AnnotationAccessors.origin
        }.apply {
            parent = owner.getPackageFragment()
            superTypes = listOf(plugin.irBuiltIns.anyType)
            createThisReceiverParameter()
        }
        val method = plugin.irFactory.buildFun {
            name = Name.identifier("read")
            returnType = plugin.irBuiltIns.listClass.typeWith(plugin.irBuiltIns.annotationType)
            origin = if (file == null) IrDeclarationOrigin.IR_EXTERNAL_DECLARATION_STUB else this@AnnotationAccessors.origin
        }.apply { parent = holder }
        holder.declarations += method
        if (file != null) {
            val builder = DeclarationIrBuilder(plugin, method.symbol)
            val value = members.annotations(builder, method, owner) ?: return null
            method.body = builder.irBlockBody { +irReturn(value) }
            file.declarations += holder
        }
        return method
    }
}
