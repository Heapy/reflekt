package io.heapy.reflekt.plugin.analysis

import io.heapy.reflekt.model.*
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.descriptors.ClassKind
import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.expressions.*
import org.jetbrains.kotlin.ir.types.*
import org.jetbrains.kotlin.ir.util.*
import org.jetbrains.kotlin.name.FqName

private val jvmField = FqName("kotlin.jvm.JvmField")

internal const val ANNOTATION_FACTORY_KEY = "io.heapy.reflekt.annotation.factory.v2"

internal fun IrPluginContext.hasAnnotationFactory(type: IrClass): Boolean =
    metadataDeclarationRegistrar.getCustomMetadataExtension(type, ANNOTATION_FACTORY_KEY) != null

/** A plain Kotlin JAR has no reader for a private class literal. Copying that default
 * would reference an inaccessible class even in the cold branch of an indexed read. */
internal class AnnotationAccess(
    private val plugin: IrPluginContext, private val file: IrFile, private val scope: IndexScope,
) {
    // Both positive and negative proofs can change without altering the annotation class.
    // Memoize the traversal per source file so each dependent receives the same lookups.
    private val defaults = mutableMapOf<IrValueParameter, Boolean>()
    private val memberGroups = mutableMapOf<IrClass, Boolean>()
    private val classReads = mutableMapOf<IrClass, Int>()
    private val argumentReads = mutableMapOf<IrClass, Boolean>()
    private val signatures = mutableMapOf<IrClass, List<SignatureHeaders>>()
    private val record: (IrClass) -> Unit = { if (it.fileOrNull !== file) plugin.recordLookup(it, file) }

    private val overloads by lazy { OverloadHeaders(plugin.irBuiltIns, record) }

    // A replacement library can add an enum default, even to a marker.
    // An indexed factory supplies those new elements to already compiled callers.
    private val replaceable: (IrClass) -> Boolean = { !scope.inCurrentModule(it) && plugin.hasAnnotationFactory(it) }

    fun mayInitializeEnum(source: IrAnnotationContainer): Boolean = source.annotations.any { annotation ->
        val type = annotation.classSymbol.owner
        if (!type.isRuntimeAnnotation()) return@any false
        record(type)
        replaceable(type) || type.primaryConstructor?.parameters?.any {
            it.type.containsEnumArray(inArray = true, record = record, replaceable = replaceable)
        } == true
    }

    // A superclass participates in Class.getAnnotation even without @Inherited.
    // Interfaces are inspected separately when Full walks the type hierarchy.
    fun classLookup(owner: IrClass): Int {
        var bits = hierarchy(owner)
        if (!scope.inCurrentModule(owner)) return bits
        if (hasParentArguments(owner)) bits = bits or CLASS_INTERFACE_ANNOTATIONS
        if (signatureHeaders(owner).isNotEmpty()) bits = bits or CLASS_SIGNATURE_ANNOTATIONS
        return if (hasNestedHeaders(owner)) bits or CLASS_NESTED_ANNOTATIONS else bits
    }

    // Descriptor reads can involve private declarations. JVM overload lookup
    // only compares inheritable members and belongs to the consuming query.
    fun needsHeaderReader(owner: IrClass) = hasNestedHeaders(owner) ||
        !lookupJvmMethodAnnotations && signatureHeaders(owner).isNotEmpty()

    private fun hasNestedHeaders(owner: IrClass): Boolean {
        for (child in owner.declarations) {
            if (child !is IrClass || child.isLocal || child.kind == ClassKind.ENUM_ENTRY) continue
            if (hierarchy(child) and CLASS_ANNOTATION_LOOKUP != 0) return true
        }
        return false
    }

    // Both versions deserialize bound properties. Only descriptor-based member
    // enumeration also resolves every declared function and its type arguments.
    fun signatureHeaders(owner: IrClass): List<SignatureHeaders> = signatures.getOrPut(owner) {
        val from = if (lookupJvmMethodAnnotations && !scope.indexed(owner)) file else owner.fileOrNull
        fun include(type: IrClass): Boolean {
            // The child can inherit a public method whose JVM signature names a
            // package-private type. A header must obey the same access as a member row.
            return type != owner && hierarchy(type) and CLASS_ANNOTATION_LOOKUP != 0 &&
                (from != null && type.fileOrNull === from || !type.hasPrivateOwner(from, record))
        }
        val descriptors = owner.signatureHeaders(::include)
        if (lookupJvmMethodAnnotations) descriptors + overloads.groups(owner, ::include) else descriptors
    }

    // JVM callers inspect direct classifiers and erased constructor bounds.
    // Rendering a missing argument can also visit nested type arguments.
    fun needsCallerHeaders(target: IrFunction): Boolean {
        val constructor = target is IrConstructor
        if (!constructor && !lookupJvmMethodAnnotations) return false
        for (slot in target.parameters) {
            if (slot.kind == IrParameterKind.DispatchReceiver) continue
            if (marked(slot.type) || constructor && slot.type.classOrNull == null && marked(slot.type.eraseTypeParameters()))
                return true
        }
        return !constructor && marked(target.returnType)
    }

    // A descriptor type resolves a class variable only when its classifier
    // is inspected. Keep Full's native token when that lookup is observable.
    fun needsBoundReturn(target: IrFunction): Boolean {
        if (lookupJvmMethodAnnotations || target !is IrSimpleFunction) return false
        fun variable(type: IrType): Boolean {
            if (type !is IrSimpleType) return false
            val parameter = type.classifier.owner as? IrTypeParameter
            if (parameter != null) return parameter.parent is IrClass && parameter.superTypes.any(::marked)
            return type.arguments.any { it.typeOrNull?.let(::variable) == true }
        }
        return variable(target.returnType)
    }

    private fun marked(type: IrType): Boolean {
        if (type !is IrSimpleType) return false
        val classifier = type.classOrNull?.owner ?: return false
        return hierarchy(classifier) and CLASS_ANNOTATION_LOOKUP != 0 ||
            type.arguments.any { it.typeOrNull?.let(::marked) == true }
    }

    private fun hierarchy(owner: IrClass): Int = classReads.getOrPut(owner) { inspectHierarchy(owner) }

    // A type argument can point back to its own declaration (Comparable<Self>).
    // Only recurse along inheritance edges, after the class header cache is complete.
    private fun hasParentArguments(owner: IrClass): Boolean = argumentReads.getOrPut(owner) {
        scope.inCurrentModule(owner) && owner.superTypes.any { edge ->
            edge is IrSimpleType && (edge.arguments.any { it.typeOrNull?.let(::marked) == true } ||
                edge.classOrNull?.owner?.let(::hasParentArguments) == true)
        }
    }

    private fun inspectHierarchy(owner: IrClass): Int {
        if (!scope.inCurrentModule(owner)) {
            val name = owner.fqNameWhenAvailable?.asString()
            if (name != null && (name.startsWith("kotlin.") || name.startsWith("java."))) return 0
            // A replacement may add an annotation or a superinterface.
            return CLASS_ANNOTATION_LOOKUP or CLASS_INTERFACE_ANNOTATIONS
        }
        record(owner)
        var bits = if (mayInitializeEnum(owner)) CLASS_ANNOTATION_LOOKUP else 0
        for (edge in owner.superTypes) {
            if (edge.isAny()) continue
            val parent = edge.classOrNull?.owner ?: continue
            val inherited = hierarchy(parent)
            if (inherited == 0) continue
            bits = bits or if (parent.isInterface) CLASS_INTERFACE_ANNOTATIONS else inherited
        }
        return bits
    }

    // The JVM moves class companion fields onto the enclosing type. An
    // interface keeps ordinary fields on its companion and copies constants.
    fun annotationFields(owner: IrClass): List<IrField> = buildList {
        val inInterface = owner.isCompanion && owner.parentClassOrNull?.isInterface == true
        fun collect(source: IrClass, outer: Boolean) {
            for (property in source.declarations.filterIsInstance<IrProperty>()) {
                val field = property.backingField ?: continue
                val exposed = field.hasAnnotation(jvmField)
                val present = when {
                    outer -> !owner.isInterface || exposed || property.isConst
                    owner.isCompanion -> inInterface && !exposed
                    else -> true
                }
                if (present && mayInitializeEnum(field)) add(field)
            }
        }
        collect(owner, false)
        owner.companionDeclaration()?.let { collect(it, true) }
    }

    // Both versions use descriptors for a bound member property. Full 2.5
    // otherwise reads the member's JVM annotation table independently.
    fun needsAnnotationScan(owner: IrClass): Boolean = memberGroups.getOrPut(owner) {
        if (lookupJvmMethodAnnotations && owner.declarations.none { it is IrProperty && it.hasAnnotatedAccessor() })
            return@getOrPut false
        if (owner.companionDeclaration()?.declarations?.any { it.hasStaticAnnotations() } == true)
            return@getOrPut true
        if (annotationFields(owner).isNotEmpty()) return@getOrPut true
        owner.declarations.any { declaration ->
            when (declaration) {
                is IrFunction -> declaration.loadsEnum()
                is IrProperty -> mayInitializeEnum(declaration.annotationDeclaration()) ||
                    declaration.getter?.loadsEnum() == true || declaration.setter?.loadsEnum() == true
                else -> false
            }
        }
    }

    private fun IrFunction.loadsEnum() = mayInitializeEnum(annotationDeclaration()) ||
        parameters.any { mayInitializeEnum(it.annotationDeclaration()) }

    private fun IrDeclaration.hasStaticAnnotations(): Boolean = when (this) {
        is IrSimpleFunction -> hasAnnotation(jvmStatic) && loadsEnum()
        is IrProperty -> {
            val both = hasAnnotation(jvmStatic)
            fun IrSimpleFunction.copied() = (both || hasAnnotation(jvmStatic)) && loadsEnum()
            getter?.copied() == true || setter?.copied() == true
        }
        else -> false
    }

    private fun IrProperty.hasAnnotatedAccessor(): Boolean {
        fun IrFunction.marked() = annotationDeclaration().hasBinaryAnnotations() ||
            parameters.any { it.annotationDeclaration().hasBinaryAnnotations() }
        return annotationDeclaration().hasBinaryAnnotations() || getter?.marked() == true || setter?.marked() == true
    }

    fun constructor(call: IrAnnotation): IrConstructor? {
        val owner = call.classSymbol.owner
        val ctor = owner.annotationConstructor() ?: owner.primaryConstructor?.takeIf { owner.parent === file }
        return ctor?.takeIf { canRead(call, it) }
    }

    fun canRead(parameter: IrValueParameter): Boolean = defaults.getOrPut(parameter) {
        val value = parameter.defaultValue?.expression ?: return@getOrPut true
        val owner = (parameter.parent as IrConstructor).parentAsClass
        record(owner)
        // A local indexed owner and its synthetic readers stay in the declaring file across IC rounds.
        val accessible = scope.inCurrentModule(owner) || !value.containsPrivateType(record) ||
            plugin.hiddenFacts(owner).annotationAccessor
        accessible && canRead(value)
    }

    private fun canRead(call: IrConstructorCall, ctor: IrConstructor): Boolean = ctor.parameters.all { parameter ->
        val value = call.argument(parameter)
        if (value == null) canRead(parameter)
        else canRead(value) && (!value.needsInitialization(parameter, record) || canRead(parameter))
    }

    private fun canRead(value: IrExpression): Boolean = when (value) {
        is IrVararg -> value.elements.all { it !is IrExpression || canRead(it) }
        is IrConstructorCall -> value.type.classOrNull?.owner?.annotationConstructor()?.let { canRead(value, it) } ?: true
        else -> true
    }
}

// K2 stores top-level annotation arguments by name and nested constructor calls by position.
internal fun IrConstructorCall.argument(parameter: IrValueParameter): IrExpression? =
    if (this is IrAnnotation) argumentMapping[parameter.name] else arguments[parameter.indexInParameters]

internal fun IrExpression.needsInitialization(parameter: IrValueParameter, record: (IrClass) -> Unit = {}) =
    mayOmitEnum() && parameter.type.containsEnumArray(record = record)

private fun IrExpression.mayOmitEnum(): Boolean = when (this) {
    is IrVararg -> elements.isEmpty() || elements.any { (it as? IrExpression)?.mayOmitEnum() == true }
    is IrAnnotation -> true
    is IrConstructorCall -> arguments.any { it == null || it.mayOmitEnum() }
    else -> false
}

/** Replacing an array, even inside another annotation, can hide its only enum reference. */
internal fun IrType.containsEnumArray(
    inArray: Boolean = false, visited: MutableSet<Pair<IrClass, Boolean>>? = null,
    record: (IrClass) -> Unit = {},
    replaceable: (IrClass) -> Boolean = { false },
): Boolean {
    val array = isArray()
    val element = if (array) (this as IrSimpleType).arguments.single().typeOrNull else this
    val owner = element?.classOrNull?.owner ?: return false
    return when (owner.kind) {
        ClassKind.ENUM_CLASS -> inArray || array
        ClassKind.ANNOTATION_CLASS -> {
            // A shared subtree contributes at most once in each context, inside and outside arrays.
            val nested = inArray || array
            val seen = visited ?: hashSetOf()
            if (!seen.add(owner to nested)) return false
            // A nested signature can introduce an enum without changing the enclosing annotation.
            record(owner)
            replaceable(owner) || owner.annotationConstructor()?.parameters?.any {
                it.type.containsEnumArray(nested, seen, record, replaceable)
            } == true
        }
        else -> false
    }
}
