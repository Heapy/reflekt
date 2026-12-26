package io.heapy.reflekt.plugin.analysis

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

    fun record(type: IrClass, file: IrFile, members: Boolean = false) {
        context.recordLookup(type, file)
        if (!members) return
        // Kotlin invalidates the SAM lookup when names are added as well as removed.
        val name = type.fqNameWhenAvailable?.asString() ?: return
        tracker?.record(file.fileEntry.name, Position.NO_POSITION, name, ScopeKind.CLASSIFIER, SAM_LOOKUP_NAME.asString())
    }
}
