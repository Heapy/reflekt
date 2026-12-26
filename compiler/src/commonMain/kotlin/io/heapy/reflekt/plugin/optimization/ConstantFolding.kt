package io.heapy.reflekt.plugin.optimization

import io.heapy.reflekt.ClassOperation
import io.heapy.reflekt.plugin.analysis.modifierBits
import io.heapy.reflekt.plugin.recognition.*
import org.jetbrains.kotlin.ir.builders.*
import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.expressions.*
import org.jetbrains.kotlin.ir.expressions.impl.IrGetEnumValueImpl
import org.jetbrains.kotlin.ir.types.*
import org.jetbrains.kotlin.ir.util.*

internal fun IrBuilderWithScope.foldConstant(call: IrCall, type: IrClass, rule: Rule): IrExpression? {
    if (type.isFromJava()) return null
    if (rule == Rule.Intrinsic.SIMPLE_NAME) return irString(type.name.asString())
    if (rule == Rule.Intrinsic.QUALIFIED_NAME) return irString(requireNotNull(type.fqNameWhenAvailable).asString())
    val operation = (rule as? Rule.ClassQuery)?.operation ?: return null
    if (operation.modifier != 0) return irBoolean(type.modifierBits() and operation.modifier != 0)
    if (operation != ClassOperation.VISIBILITY) return null
    val visibility = type.visibility.name.uppercase()
    val entry = call.type.classOrNull?.owner?.declarations?.filterIsInstance<IrEnumEntry>()
        ?.singleOrNull { it.name.asString() == visibility } ?: return null
    return IrGetEnumValueImpl(startOffset, endOffset, call.type.makeNotNull(), entry.symbol)
}
