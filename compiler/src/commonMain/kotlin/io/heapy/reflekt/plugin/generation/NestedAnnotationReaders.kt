package io.heapy.reflekt.plugin.generation

import io.heapy.reflekt.model.CLASS_ANNOTATION_LOOKUP
import io.heapy.reflekt.model.ClassOperation
import io.heapy.reflekt.plugin.analysis.*
import io.heapy.reflekt.plugin.symbols.CompilerSymbols
import io.heapy.reflekt.plugin.symbols.enumValue
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.backend.common.lower.DeclarationIrBuilder
import org.jetbrains.kotlin.ir.builders.*
import org.jetbrains.kotlin.ir.builders.declarations.addValueParameter
import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.util.*

/** An excluded owner has no provider. Keep the ordered reads with the declarations
 * so an edit of only the caller never needs private class literals. */
internal class NestedAnnotationReaders(
    private val context: IrPluginContext, private val symbols: CompilerSymbols,
    private val index: IndexScope, owners: List<IrClass>,
) {
    private val readers = owners.associateWithTo(mutableMapOf(), ::build)

    fun call(builder: IrBuilderWithScope, target: LiteralTarget): IrExpression? {
        val query = target.query ?: return null
        if (target.lite) return null
        if (!query.readsNestedClasses(lookupJvmMethodAnnotations) && !query.readsSignatures(lookupJvmMethodAnnotations)) return null
        val owner = target.type
        val reader = if (target.hidden.nestedReader && target.origin == IndexOrigin.UNINDEXED)
            readers.getOrPut(owner) { build(owner) } else readers[owner] ?: return null
        return with(builder) { irCall(reader).apply { arguments[0] = irBoolean(query.companionQuery) } }
    }

    private fun build(owner: IrClass): IrSimpleFunction {
        val holder = context.annotationHolder(owner, "ReflektHeaders")
        val method = context.reader(holder, "read", context.irBuiltIns.unitType)
        val stop = method.addValueParameter("stopAtCompanion", context.irBuiltIns.booleanType)
        val file = owner.fileOrNull ?: return method
        val prepare = symbols.links(file).prepareClassQuery
        method.body = DeclarationIrBuilder(context, method.symbol).irBlockBody {
            fun read(type: IrClass) = irCall(prepare).apply {
                arguments[0] = ownerToken(type)
                arguments[1] = enumValue(symbol.owner.parameters[1].type, ClassOperation.ANNOTATIONS)
                arguments[2] = irInt(CLASS_ANNOTATION_LOOKUP)
            }
            val signatures = index.annotationAccess(file).signatureHeaders(owner).filter { it.forEnumeration }
            if (signatures.isNotEmpty() || lookupJvmMethodAnnotations) {
                +irIfThen(context.irBuiltIns.unitType, irEquals(irGet(stop), irBoolean(false)), irBlock {
                    for (group in signatures) for (type in group.types) +read(type)
                    if (lookupJvmMethodAnnotations) +irReturnUnit()
                })
            }
            for (child in owner.nestedTypes()) {
                +read(child)
                if (child.isCompanion) +irIfThen(context.irBuiltIns.unitType, irGet(stop), irReturnUnit())
            }
        }
        file.declarations += holder
        return method
    }
}
