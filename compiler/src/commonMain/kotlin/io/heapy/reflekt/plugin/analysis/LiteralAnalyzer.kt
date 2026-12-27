package io.heapy.reflekt.plugin.analysis

import io.heapy.reflekt.model.*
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
    val constructor: IrConstructor?, val lite: Boolean, private val types: TypeAnalyzer,
    val hidden: HiddenFacts,
) {
    val query get() = (rule as? Rule.ClassQuery)?.operation
    val needsMembers get() = query?.emittedByMembers == true || constructor != null
    val missingConstructor get() = query == ClassOperation.CREATE_INSTANCE &&
        type.typeParameters.isEmpty() && constructor == null

    // A second public constructor of the same arity may also accept the arguments by contravariance.
    val uniqueFactory: Boolean
        get() = constructor != null && !type.isFromJava() && type.constructors.none {
            it !== constructor && it.visibility == PUBLIC && it.parameters.size == constructor.parameters.size
        }

    /** Prove coverage from the same shapes used by the index and direct emitters. */
    fun indexCovers(): Boolean {
        if (origin != IndexOrigin.FILE && origin != IndexOrigin.MODULE) return false
        val operation = query ?: return when (rule) {
            Rule.Intrinsic.CONSTRUCTOR -> constructor != null
            is Rule.Helper -> rule.literal == LiteralOperation.LITE_CLASS
            else -> false
        }
        if (operation.modifier != 0) return true
        if (hidden.blocks(operation)) return false
        if (operation.selectsMembers) return type.coversMembers(operation)
        return when (operation) {
            ClassOperation.VISIBILITY, ClassOperation.OBJECT_INSTANCE, ClassOperation.STAR_PROJECTED_TYPE -> true
            ClassOperation.COMPANION_OBJECT, ClassOperation.COMPANION_OBJECT_INSTANCE ->
                type.companionDeclaration()?.let { it.visibility == PUBLIC } ?: true
            ClassOperation.ANNOTATIONS -> type.hasClassAnnotationTable() && type.annotations.all {
                val annotation = it.classSymbol.owner
                !annotation.isRuntimeAnnotation() || annotation.annotationConstructor() != null
            }
            ClassOperation.TYPE_PARAMETERS -> type.typeParameters.isEmpty()
            ClassOperation.CREATE_INSTANCE -> constructor != null
            ClassOperation.CONSTRUCTORS, ClassOperation.PRIMARY_CONSTRUCTOR ->
                analyzeCallables(type, operation, null) != null
            ClassOperation.SUPERTYPES, ClassOperation.ALL_SUPERTYPES ->
                !type.isInner && type.typeParameters.isEmpty() && types.supertypes(type, operation) != null
            ClassOperation.SUPERCLASSES, ClassOperation.ALL_SUPERCLASSES,
            ClassOperation.NESTED_CLASSES, ClassOperation.SEALED_SUBCLASSES -> types.relatedClasses(type, operation) != null
            else -> false
        }
    }
}

internal class LiteralAnalyzer(
    private val context: IrPluginContext, private val index: IndexScope, private val recognizer: ReflectionRecognizer,
) {
    private val types = TypeAnalyzer(context)

    fun analyze(
        call: IrCall, operation: ReflectionOperation, file: IrFile, lite: IrClassReference? = null,
    ): LiteralTarget? {
        val type = recognizer.literalClass(call, operation, lite) ?: return null
        val rule = operation.rule
        val hidden = context.hiddenFacts(type)
        val constructor = when {
            type.typeParameters.isNotEmpty() || type.modifierBits() and CLASS_CONCRETE == 0 -> null
            rule == Rule.Intrinsic.CONSTRUCTOR -> factory(type, call)
            rule is Rule.ClassQuery && rule.operation == ClassOperation.CREATE_INSTANCE && !type.isInner && !hidden.creator ->
                type.constructors.singleOrNull { candidate -> candidate.parameters.all { it.defaultValue != null } }
                    ?.takeIf { it.visibility == PUBLIC }
            else -> null
        }
        val origin = index.origin(type, file, (rule as? Rule.ClassQuery)?.operation)
        return LiteralTarget(type, origin, rule, constructor, lite != null, types, hidden)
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
