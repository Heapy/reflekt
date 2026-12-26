package io.heapy.reflekt.plugin.analysis

import org.jetbrains.kotlin.descriptors.ClassKind
import org.jetbrains.kotlin.descriptors.DescriptorVisibilities
import org.jetbrains.kotlin.ir.declarations.IrFunction
import org.jetbrains.kotlin.ir.util.*

internal fun canGenerateInvoker(target: IrFunction) =
    target.visibility in setOf(DescriptorVisibilities.PUBLIC, DescriptorVisibilities.INTERNAL,
        DescriptorVisibilities.PROTECTED, DescriptorVisibilities.PRIVATE) &&
        (target.visibility == DescriptorVisibilities.PUBLIC || !target.isFakeOverride)

// The backend cannot add synthetic accessors to java.lang.Enum.
internal fun IrFunction.isInheritedEnumMethod(): Boolean =
    isFakeOverride && parentClassOrNull?.kind == ClassKind.ENUM_CLASS && parameters.size == 1 &&
        (name.asString() == "clone" || name.asString() == "finalize")
