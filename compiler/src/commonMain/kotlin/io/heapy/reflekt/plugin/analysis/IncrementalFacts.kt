package io.heapy.reflekt.plugin.analysis

import io.heapy.reflekt.model.CLASS_CONCRETE
import io.heapy.reflekt.model.ClassOperation
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.descriptors.ClassKind
import org.jetbrains.kotlin.descriptors.DescriptorVisibilities.PRIVATE
import org.jetbrains.kotlin.descriptors.DescriptorVisibilities.PUBLIC
import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.types.classOrNull
import org.jetbrains.kotlin.ir.types.isAny
import org.jetbrains.kotlin.ir.util.*

private const val KEY = "io.heapy.reflekt.hidden.v1"
private const val CREATOR = 1
private const val CTOR = 1 shl 1
private const val PRIMARY = 1 shl 2
private const val NESTED = 1 shl 3
private const val COMPANION = 1 shl 4
private const val METHOD = 1 shl 5
private const val PROPERTY = 1 shl 6
private const val EXTENSION_METHOD = 1 shl 7
private const val EXTENSION_PROPERTY = 1 shl 8
private const val ANNOTATION_ACCESSOR = 1 shl 9
private const val PARENT_METHODS = 1 shl 10
private const val PARENT_PROPERTIES = 1 shl 11
private const val NESTED_READER = 1 shl 12
private const val METHODS = METHOD or EXTENSION_METHOD
private const val PROPERTIES = PROPERTY or EXTENSION_PROPERTY

/** K2 omits private declarations from the IR of an unchanged class read from the output directory. */
internal class HiddenFacts(private val data: ByteArray) {
    private val bits = (data[0].toInt() and 255) or (data[1].toInt() shl 8)
    val parentRows get() = bits and (PARENT_METHODS or PARENT_PROPERTIES)
    val creator get() = bits and CREATOR != 0
    val annotationAccessor get() = bits and ANNOTATION_ACCESSOR != 0
    val nestedReader get() = bits and NESTED_READER != 0

    fun blocks(query: ClassOperation, name: String? = null): Boolean {
        if (bits == 0) return false
        if (query == ClassOperation.MEMBERS && name != null)
            return name in data.decodeToString(2).split('\u0000')
        val mask = when (query) {
            ClassOperation.CONSTRUCTORS -> CTOR
            ClassOperation.PRIMARY_CONSTRUCTOR -> PRIMARY
            ClassOperation.NESTED_CLASSES -> NESTED
            ClassOperation.COMPANION_OBJECT, ClassOperation.COMPANION_OBJECT_INSTANCE -> COMPANION
            else -> memberMask(query)
        }
        return bits and mask != 0
    }

    private fun memberMask(query: ClassOperation): Int {
        if (!query.selectsMembers) return 0
        val members = (if (query.functions) METHODS else 0) or (if (query.properties) PROPERTIES else 0)
        return when (query.extensions) {
            true -> members and (EXTENSION_METHOD or EXTENSION_PROPERTY)
            false -> members and (METHOD or PROPERTY)
            null -> members
        }
    }

    companion object { val NONE = HiddenFacts(byteArrayOf(0, 0)) }
}

internal fun IrPluginContext.hiddenFacts(type: IrClass): HiddenFacts {
    if (type.fileOrNull != null || type.isFromJava()) return HiddenFacts.NONE
    val data = metadataDeclarationRegistrar.getCustomMetadataExtension(type, KEY) ?: return HiddenFacts.NONE
    return HiddenFacts(data)
}

/** Kotlin IC compares class-level compiler plugin data. Publish only facts that can invalidate
 * cross-file plans, never implementation bodies. A named lookup depends on private overloads too.
 */
internal class IncrementalFacts(private val context: IrPluginContext, private val diagnostics: Boolean) {
    // A visibility-only edit can add or remove a holder without changing a public signature.
    private fun readers(values: Boolean, nested: Boolean): Int =
        (if (values) ANNOTATION_ACCESSOR else 0) or (if (nested) NESTED_READER else 0)

    fun publish(type: IrClass, indexed: Boolean, annotationAccessor: Boolean, nestedReader: Boolean, parentRows: ParentRows) {
        var bits = readers(annotationAccessor, nestedReader)
        // A class that delegates rows to its own parent still needs a complete declared group.
        val privateMask = if (indexed && !diagnostics) METHODS or PROPERTIES else -1
        var names: MutableSet<String>? = null
        for (entry in type.declarations) {
            if (indexed) bits = bits or parentRows.record(type, entry)
            if (entry is IrConstructor && entry.hiddenCreator(type)) bits = bits or CREATOR
            if ((entry as? IrDeclarationWithVisibility)?.visibility != PRIVATE) continue
            val blocked = entry.blockedQueries(indexed)
            bits = bits or (blocked and privateMask)
            if (!indexed && blocked and (METHODS or PROPERTIES) != 0) {
                if (names == null) names = sortedSetOf()
                names += (entry as IrDeclarationWithName).name.asString()
            }
        }
        if (bits == 0) return
        val header = byteArrayOf(bits.toByte(), (bits shr 8).toByte())
        val data = if (names == null) header else header + names.joinToString("\u0000").encodeToByteArray()
        context.metadataDeclarationRegistrar.addCustomMetadataExtension(type, KEY, data)
    }

    private fun IrConstructor.hiddenCreator(type: IrClass) = visibility != PUBLIC &&
        !type.isInner && type.typeParameters.isEmpty() && type.modifierBits() and CLASS_CONCRETE != 0 &&
        parameters.all { it.hasDefaultValue() }

    private fun IrDeclaration.blockedQueries(indexed: Boolean): Int = when (this) {
        is IrConstructor -> if (isPrimary) CTOR or PRIMARY else CTOR
        is IrClass -> if (isCompanion) NESTED or COMPANION else NESTED
        is IrSimpleFunction -> when {
            !isInstanceMethod() -> 0
            indexed -> if (supportsMethodIndex()) 0 else METHODS
            isExtension() -> EXTENSION_METHOD
            else -> METHOD
        }
        is IrProperty -> when {
            indexed -> if (supportsPropertyIndex()) 0 else PROPERTIES
            getter?.isExtension() == true -> EXTENSION_PROPERTY
            else -> PROPERTY
        }
        else -> 0
    }

    private fun IrFunction.isExtension() = parameters.any { it.kind == IrParameterKind.ExtensionReceiver }
}

/** Resolve inherited rows before lowering, so diagnostics and generation see the same omissions. */
internal class ParentRows(private val context: IrPluginContext, private val scope: IndexScope) {
    private val delegated = mutableSetOf<IrDeclaration>()
    private val masks = mutableMapOf<IrClass, Int>()

    operator fun contains(declaration: IrDeclaration): Boolean = declaration in delegated

    fun record(type: IrClass, entry: IrDeclaration): Int {
        val category = when {
            entry is IrSimpleFunction && entry.isInstanceMethod() && entry.needsParentRow(context) -> PARENT_METHODS
            entry is IrProperty && entry.needsParentRow(context) -> PARENT_PROPERTIES
            else -> return 0
        }
        delegated += entry
        masks[type] = (masks[type] ?: 0) or category
        return category
    }

    fun missing(type: IrClass, query: ClassOperation): Boolean {
        val wanted = (if (query.functions) PARENT_METHODS else 0) or (if (query.properties) PARENT_PROPERTIES else 0)
        return missing(type, wanted)
    }

    private fun missing(type: IrClass, wanted: Int): Boolean {
        val required = (masks[type] ?: context.hiddenFacts(type).parentRows) and wanted
        if (required == 0) return false
        // Mirror MetadataBuilder.buildFor. Every direct edge must supply each delegated category.
        return type.superTypes.any { edge ->
            if (edge.isAny()) return@any false
            val owner = edge.classOrNull?.owner ?: return@any true
            if (owner.kind == ClassKind.INTERFACE && scope.hasOnlyMarkerInterfaces(type)) return@any false
            !scope.inCurrentModule(owner) || !scope.indexed(owner) || !owner.supplies(required) || missing(owner, required)
        }
    }

    private fun IrClass.supplies(mask: Int): Boolean {
        val hidden = context.hiddenFacts(this)
        val delegated = masks[this] ?: hidden.parentRows
        fun covered(category: Int, query: ClassOperation): Boolean {
            if (mask and category == 0) return true
            // Linking a delegated group requires complete declarations. A self-contained parent
            // can instead publish the inheritable group even when a private row is missing.
            val inheritedOnly = delegated and category == 0
            return (inheritedOnly || !hidden.blocks(query)) && coversMembers(query, inheritedOnly)
        }
        return covered(PARENT_METHODS, ClassOperation.FUNCTIONS) &&
            covered(PARENT_PROPERTIES, ClassOperation.MEMBER_PROPERTIES)
    }
}
