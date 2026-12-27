package io.heapy.reflekt.plugin.optimization

import io.heapy.reflekt.model.ClassOperation
import io.heapy.reflekt.plugin.analysis.LiteralTarget
import io.heapy.reflekt.plugin.analysis.modifierBits
import io.heapy.reflekt.plugin.optimization.Specialization.Constant
import io.heapy.reflekt.plugin.recognition.Rule
import org.jetbrains.kotlin.ir.util.*

internal fun LiteralTarget.foldConstant(): Constant? {
    if (type.isFromJava()) return null
    if (rule == Rule.Intrinsic.SIMPLE_NAME) return Constant.Name(type.name.asString())
    if (rule == Rule.Intrinsic.QUALIFIED_NAME) return Constant.Name(requireNotNull(type.fqNameWhenAvailable).asString())
    val operation = query ?: return null
    if (operation.modifier != 0) return Constant.Flag(type.modifierBits() and operation.modifier != 0)
    if (operation == ClassOperation.VISIBILITY) return Constant.Visibility(type.visibility.name.uppercase())
    return null
}
