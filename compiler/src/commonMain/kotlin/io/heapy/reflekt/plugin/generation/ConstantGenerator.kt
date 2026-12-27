package io.heapy.reflekt.plugin.generation

import io.heapy.reflekt.plugin.optimization.Specialization.Constant
import org.jetbrains.kotlin.ir.builders.*
import org.jetbrains.kotlin.ir.declarations.IrEnumEntry
import org.jetbrains.kotlin.ir.expressions.*
import org.jetbrains.kotlin.ir.expressions.impl.IrGetEnumValueImpl
import org.jetbrains.kotlin.ir.types.*

internal fun IrBuilderWithScope.emitConstant(call: IrCall, value: Constant): IrExpression? = when (value) {
    is Constant.Flag -> irBoolean(value.value)
    is Constant.Name -> irString(value.value)
    is Constant.Visibility -> call.type.classOrNull?.owner?.declarations?.filterIsInstance<IrEnumEntry>()
        ?.singleOrNull { it.name.asString() == value.entry }
        ?.let { IrGetEnumValueImpl(startOffset, endOffset, call.type.makeNotNull(), it.symbol) }
}
