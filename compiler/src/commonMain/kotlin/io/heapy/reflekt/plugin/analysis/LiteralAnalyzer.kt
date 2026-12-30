package io.heapy.reflekt.plugin.analysis

import io.heapy.reflekt.model.*
import io.heapy.reflekt.plugin.recognition.*
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.descriptors.DescriptorVisibilities.PUBLIC
import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.expressions.*
import org.jetbrains.kotlin.ir.types.*
import org.jetbrains.kotlin.ir.util.*
import org.jetbrains.kotlin.load.kotlin.KotlinJvmBinarySourceElement
import org.jetbrains.kotlin.metadata.deserialization.Flags
import org.jetbrains.kotlin.metadata.jvm.deserialization.JvmProtoBufUtil

/** Facts from the original call, before visiting children can rewrite the receiver. */
internal class LiteralTarget(
    val type: IrClass, val origin: IndexOrigin, val rule: Rule,
    val constructor: IrConstructor?, val lite: Boolean, private val types: TypeAnalyzer,
    val hidden: HiddenFacts, val linksMembers: Boolean, val invalidDependency: Boolean,
    private val annotationAccess: AnnotationAccess,
) {
    val query get() = (rule as? Rule.ClassQuery)?.operation
    val annotationLookup: Int
        get() {
            val operation = query ?: return 0
            if (lite) return 0
            var bits = annotationAccess.classLookup(type)
            if (lookupJvmMethodAnnotations || !operation.functions && !operation.properties)
                bits = bits and CLASS_SIGNATURE_ANNOTATIONS.inv()
            if (bits == 0) return 0
            if (!operation.readsRelatedClasses) return bits and CLASS_ANNOTATION_LOOKUP
            return if (lookupJvmMethodAnnotations) bits or CLASS_JVM_MEMBER_DISPATCH else bits
        }
    val needsMembers get() = query?.emittedByMembers == true || constructor != null || invalidDependency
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
        // Source symbols cannot prove that the installed ancestor supplies a provider.
        if (operation.selectsMembers) return !linksMembers && type.coversMembers(operation)
        return when (operation) {
            ClassOperation.VISIBILITY, ClassOperation.OBJECT_INSTANCE, ClassOperation.STAR_PROJECTED_TYPE -> true
            ClassOperation.COMPANION_OBJECT, ClassOperation.COMPANION_OBJECT_INSTANCE ->
                type.companionDeclaration()?.hasAccessibleCompanionField() ?: true
            ClassOperation.ANNOTATIONS -> type.hasClassAnnotationTable() && type.annotations.all {
                val annotation = it.classSymbol.owner
                !annotation.isRuntimeAnnotation() || annotationAccess.constructor(it) != null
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
    private val rejectedCreators = mutableMapOf<IrClass, Boolean>()

    fun analyze(
        call: IrCall, operation: ReflectionOperation, file: IrFile, lite: IrClassReference? = null,
    ): LiteralTarget? {
        val type = recognizer.literalClass(call, operation, lite) ?: return null
        val rule = operation.rule
        val hidden = context.hiddenFacts(type)
        val concrete = type.typeParameters.isEmpty() && type.modifierBits() and CLASS_CONCRETE != 0
        val create = concrete && !type.isInner && (rule as? Rule.ClassQuery)?.operation == ClassOperation.CREATE_INSTANCE
        val query = (rule as? Rule.ClassQuery)?.operation
        val origin = index.origin(type, file, query)
        val invalid = create && origin == IndexOrigin.DEPENDENCY &&
            rejectedCreators.getOrPut(type) { type.rejectDependencyCreation() }
        val constructor = when {
            !concrete || invalid -> null
            rule == Rule.Intrinsic.CONSTRUCTOR -> factory(type, call)
            create && !hidden.creator ->
                type.defaultConstructor()?.takeIf { it.visibility == PUBLIC }
            else -> null
        }
        val inherited = query?.selectsMembers == true && !query.declaredOnly && origin != IndexOrigin.DEPENDENCY
        val linked = inherited && (index.linksMembers(type) ||
            origin != IndexOrigin.UNINDEXED && index.parentRows.missing(type, query))
        return LiteralTarget(type, origin, rule, constructor, lite != null, types, hidden, linked, invalid, index.annotationAccess(file))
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

/** External Kotlin libraries without a Reflekt index still publish private constructors in Kotlin metadata. */
private fun IrClass.rejectDependencyCreation(): Boolean {
    if (constructors.none { it.visibility == PUBLIC }) return false
    val header = (source as? KotlinJvmBinarySourceElement)?.binaryClass?.classHeader ?: return false
    val classData = JvmProtoBufUtil.readClassDataFrom(header.data ?: return false, header.strings ?: return false).second
    return classData.constructorList.count { ctor ->
        ctor.valueParameterList.all { Flags.DECLARES_DEFAULT_VALUE.get(it.flags) }
    } != 1
}
