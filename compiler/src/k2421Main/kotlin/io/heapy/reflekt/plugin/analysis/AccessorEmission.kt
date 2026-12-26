package io.heapy.reflekt.plugin.analysis

import org.jetbrains.kotlin.backend.jvm.ir.needsAccessor
import org.jetbrains.kotlin.ir.declarations.IrProperty
import org.jetbrains.kotlin.ir.declarations.IrSimpleFunction

internal actual fun IrProperty.emitsAccessor(accessor: IrSimpleFunction): Boolean = needsAccessor(accessor)
