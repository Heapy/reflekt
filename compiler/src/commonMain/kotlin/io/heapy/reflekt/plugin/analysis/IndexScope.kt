package io.heapy.reflekt.plugin.analysis

import io.heapy.reflekt.model.CLASS_IMPLICIT_ANY
import io.heapy.reflekt.model.CLASS_LINK_MEMBERS
import io.heapy.reflekt.model.CLASS_MARKER_INTERFACES
import io.heapy.reflekt.model.ClassOperation
import org.jetbrains.kotlin.config.CompilerConfiguration
import org.jetbrains.kotlin.config.outputDirectory
import org.jetbrains.kotlin.load.kotlin.KotlinJvmBinarySourceElement
import org.jetbrains.kotlin.descriptors.ClassKind
import org.jetbrains.kotlin.descriptors.DescriptorVisibilities
import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.types.classOrNull
import org.jetbrains.kotlin.ir.types.isAny
import org.jetbrains.kotlin.ir.util.*

internal enum class IndexOrigin { FILE, MODULE, UNINDEXED, DEPENDENCY }

/** Kotlin IC resolves unchanged declarations from the current compilation's output directory. */
internal class IndexScope(private val includes: Set<String>, configuration: CompilerConfiguration) {
    private val output = configuration.outputDirectory?.absoluteFile?.normalize()?.invariantSeparatorsPath?.plus("/")
    private val prefixes = includes.filter { it.endsWith(".*") }.map { it.dropLast(1) }

    fun included(declaration: IrDeclarationWithName): Boolean {
        if (includes.isEmpty()) return true
        val name = declaration.fqNameWhenAvailable?.asString() ?: return false
        return name in includes || prefixes.any(name::startsWith)
    }

    fun origin(type: IrClass, file: IrFile, query: ClassOperation?): IndexOrigin = when {
        !inCurrentModule(type) -> IndexOrigin.DEPENDENCY
        !included(type) || !generateSequence(type) { it.parent as? IrClass }.all(::visible) -> IndexOrigin.UNINDEXED
        // The owner stores the companion's type. Only the companion's own entry supplies the instance.
        query == ClassOperation.COMPANION_OBJECT_INSTANCE && type.companionDeclaration()?.let(::included) == false ->
            IndexOrigin.UNINDEXED
        type.fileOrNull === file -> IndexOrigin.FILE
        else -> IndexOrigin.MODULE
    }

    private val linked = mutableMapOf<IrClass, Boolean>()

    fun classModifiers(type: IrClass): Int {
        var bits = type.modifierBits() or type.abstractCreation()
        if (type.superTypes.isNotEmpty() && type.hasImplicitAny()) bits = bits or CLASS_IMPLICIT_ANY
        if (linksMembers(type)) bits = bits or CLASS_LINK_MEMBERS
        if (type.superTypes.size > 1 && type.superTypes.all { it.classOrNull?.owner?.markerOrClass() == true }) {
            bits = bits or CLASS_MARKER_INTERFACES
        }
        return bits
    }

    // Without a fallback, a compiled marker lets indexed siblings refresh their own rows.
    private fun IrClass.markerOrClass(): Boolean =
        kind != ClassKind.INTERFACE || superTypes.all { it.isAny() } && declarations.none {
            it is IrProperty || it is IrSimpleFunction && !it.isFakeOverride && it.isInstanceMethod()
        }

    /** A local intermediate class does not make the methods of its external ancestors stable. */
    fun linksMembers(type: IrClass): Boolean = linked.getOrPut(type) {
        type.superTypes.any { edge ->
            val owner = edge.classOrNull?.owner ?: return@any false
            !edge.isAny() && !owner.isFromJava() && (!inCurrentModule(owner) || linksMembers(owner))
        }
    }

    private val externalInterfaces = mutableMapOf<IrClass, Boolean>()

    /** A dependency symbol does not prove that the installed JAR indexes this interface. */
    fun mayMissInterface(type: IrClass): Boolean = externalInterfaces.getOrPut(type) {
        type.superTypes.any { edge ->
            val owner = edge.classOrNull?.owner ?: return@any false
            if (edge.isAny() || owner.isFromJava()) return@any false
            owner.kind == ClassKind.INTERFACE && (!inCurrentModule(owner) || !included(owner) || !visible(owner)) ||
                mayMissInterface(owner)
        }
    }

    fun inCurrentModule(type: IrClass): Boolean {
        if (type.fileOrNull != null) return true
        val source = type.source as? KotlinJvmBinarySourceElement ?: return false
        return output != null && source.binaryClass.location.startsWith(output)
    }

    fun visible(type: IrClass): Boolean = type.visibility == DescriptorVisibilities.PUBLIC && type.kind != ClassKind.ENUM_ENTRY
}
