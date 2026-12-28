package io.heapy.reflekt.plugin.analysis

import io.heapy.reflekt.CONSTRUCTOR_ABI_PACKAGE
import io.heapy.reflekt.constructorAbiClass
import io.heapy.reflekt.model.ClassOperation
import org.jetbrains.kotlin.ir.util.classId
import org.jetbrains.kotlin.ir.util.isFromJava
import org.jetbrains.kotlin.resolve.jvm.JvmClassName
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.config.CompilerConfiguration
import org.jetbrains.kotlin.config.lookupTracker
import org.jetbrains.kotlin.incremental.components.Position
import org.jetbrains.kotlin.incremental.components.ScopeKind
import org.jetbrains.kotlin.ir.declarations.IrClass
import org.jetbrains.kotlin.ir.declarations.IrFile
import org.jetbrains.kotlin.ir.util.fqNameWhenAvailable
import org.jetbrains.kotlin.resolve.sam.SAM_LOOKUP_NAME

internal class IncrementalLookups(private val context: IrPluginContext, configuration: CompilerConfiguration) {
    private val tracker = configuration.lookupTracker

    fun record(target: LiteralTarget, file: IrFile, includeAncestors: Boolean = false) {
        val type = target.type
        // Edits to Java sources in this compilation dirty the declaring class, even through a Java intermediate.
        if (includeAncestors) ancestry(type, file) else context.recordLookup(type, file)
        if (!target.needsMembers) return
        if (target.origin == IndexOrigin.DEPENDENCY && target.query == ClassOperation.CREATE_INSTANCE) {
            type.classId?.let { id ->
                val key = constructorAbiClass(JvmClassName.byClassId(id).internalName)
                tracker?.record(file.fileEntry.name, Position.NO_POSITION, CONSTRUCTOR_ABI_PACKAGE, ScopeKind.PACKAGE, key)
                tracker?.record(file.fileEntry.name, Position.NO_POSITION, "$CONSTRUCTOR_ABI_PACKAGE.$key",
                    ScopeKind.CLASSIFIER, SAM_LOOKUP_NAME.asString())
            }
        }
        // Changing a related declaration's visibility or retention need not change the owner's ABI.
        // Include candidates that prevent specialization, so making them public retries the proof.
        when (target.query) {
            ClassOperation.ANNOTATIONS -> type.annotations.forEach { context.recordLookup(it.classSymbol.owner, file) }
            ClassOperation.COMPANION_OBJECT, ClassOperation.COMPANION_OBJECT_INSTANCE ->
                type.companionDeclaration()?.let { context.recordLookup(it, file) }
            ClassOperation.NESTED_CLASSES -> type.declarations.forEach { if (it is IrClass) context.recordLookup(it, file) }
            ClassOperation.SEALED_SUBCLASSES -> type.sealedSubclasses.forEach { context.recordLookup(it.owner, file) }
            else -> Unit
        }
        recordMembers(type, file)
    }

    fun ancestry(type: IrClass, file: IrFile): Set<IrClass> {
        val owners = context.ancestry(type, file)
        // Kotlin IC cannot propagate a change in a Kotlin base through an unchanged Java source.
        if (tracker != null && owners.any { it.isFromJava() }) {
            for (parent in owners) {
                if (parent !== type && !parent.isFromJava() && parent !== context.irBuiltIns.anyClass.owner)
                    recordMembers(parent, file)
            }
        }
        return owners
    }

    private fun recordMembers(type: IrClass, file: IrFile) {
        // Kotlin invalidates the SAM lookup when names are added as well as removed.
        val name = type.fqNameWhenAvailable?.asString() ?: return
        tracker?.record(file.fileEntry.name, Position.NO_POSITION, name, ScopeKind.CLASSIFIER, SAM_LOOKUP_NAME.asString())
    }
}
