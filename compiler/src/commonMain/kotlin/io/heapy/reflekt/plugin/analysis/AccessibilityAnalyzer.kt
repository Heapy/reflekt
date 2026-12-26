package io.heapy.reflekt.plugin.analysis

import org.jetbrains.kotlin.descriptors.DescriptorVisibilities
import org.jetbrains.kotlin.ir.declarations.IrFunction
import org.jetbrains.kotlin.ir.util.*

internal fun canGenerateInvoker(target: IrFunction) =
    target.visibility in setOf(DescriptorVisibilities.PUBLIC, DescriptorVisibilities.INTERNAL,
        DescriptorVisibilities.PROTECTED, DescriptorVisibilities.PRIVATE) &&
        (target.visibility == DescriptorVisibilities.PUBLIC || !target.isFakeOverride)
