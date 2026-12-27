package io.heapy.reflekt.plugin.analysis

import io.heapy.reflekt.ClassModifiers
import io.heapy.reflekt.ClassOperation
import io.heapy.reflekt.plugin.recognition.*
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.descriptors.DescriptorVisibilities.PUBLIC
import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.expressions.*
import org.jetbrains.kotlin.ir.types.*
import org.jetbrains.kotlin.ir.util.*

/** Facts from the original call, before visiting children can rewrite the receiver. */
internal class LiteralTarget(
    val type: IrClass, val origin: IndexOrigin, val rule: Rule,
    val constructor: IrConstructor?, val lite: Boolean,
) {
    val query get() = (rule as? Rule.ClassQuery)?.operation
    val needsMembers get() = query?.emittedByMembers == true || constructor != null
    val missingConstructor get() = query == ClassOperation.CREATE_INSTANCE &&
        type.typeParameters.isEmpty() && constructor == null

    /** Prove coverage from the same shapes used by the index and direct emitters. */
    fun indexCovers(): Boolean {
        if (origin != IndexOrigin.FILE && origin != IndexOrigin.MODULE) return false
        val operation = query ?: return rule == Rule.Intrinsic.CONSTRUCTOR && constructor != null
        return when {
            operation.modifier != 0 -> true
            operation == ClassOperation.VISIBILITY || operation == ClassOperation.OBJECT_INSTANCE -> true
            operation == ClassOperation.CREATE_INSTANCE -> constructor != null
            operation == ClassOperation.CONSTRUCTORS || operation == ClassOperation.PRIMARY_CONSTRUCTOR ->
                analyzeCallables(type, operation, null) != null
            operation.selection != null -> analyzeCallables(type, ClassOperation.MEMBERS, null) != null
            else -> false
        }
    }
}

internal class LiteralAnalyzer(
    private val context: IrPluginContext, private val index: IndexScope, private val recognizer: ReflectionRecognizer,
) {
    fun analyze(
        call: IrCall, operation: ReflectionOperation, file: IrFile, lite: IrClassReference? = null,
    ): LiteralTarget? {
        val type = recognizer.literalClass(call, operation, lite) ?: return null
        val rule = operation.rule
        val constructor = when {
            type.typeParameters.isNotEmpty() || type.modifierBits() and ClassModifiers.CONCRETE == 0 -> null
            rule == Rule.Intrinsic.CONSTRUCTOR -> factory(type, call)
            rule is Rule.ClassQuery && rule.operation == ClassOperation.CREATE_INSTANCE && !type.isInner ->
                type.constructors.singleOrNull { candidate -> candidate.parameters.all { it.defaultValue != null } }
                    ?.takeIf { it.visibility == PUBLIC }
            else -> null
        }
        return LiteralTarget(type, index.origin(type, file), rule, constructor, lite != null)
    }

    private fun factory(type: IrClass, call: IrCall): IrConstructor? {
        val signature = call.type as? IrSimpleType ?: return null
        if (signature.arguments.lastOrNull()?.typeOrNull != type.defaultType) return null
        val parameters = signature.arguments.dropLast(1).map { it.typeOrNull ?: return null }
        if (signature.classOrNull != context.irBuiltIns.functionN(parameters.size).symbol) return null
        return type.constructors.singleOrNull { ctor ->
            ctor.visibility == PUBLIC && ctor.parameters.map { it.type } == parameters
        }
    }
}
