package io.heapy.reflekt.plugin

import io.heapy.reflekt.plugin.analysis.hasPrivateOwner
import io.heapy.reflekt.plugin.diagnostics.Mode
import io.heapy.reflekt.plugin.diagnostics.modeKey
import io.heapy.reflekt.plugin.generation.annotationHolder
import io.heapy.reflekt.plugin.generation.reader
import io.heapy.reflekt.plugin.symbols.CompilerSymbols
import java.lang.annotation.RetentionPolicy
import java.lang.module.ModuleFinder
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.backend.common.lower.DeclarationIrBuilder
import org.jetbrains.kotlin.backend.jvm.ir.getJvmAnnotationRetention
import org.jetbrains.kotlin.cli.common.messages.CompilerMessageSeverity
import org.jetbrains.kotlin.cli.jvm.config.jvmModularRoots
import org.jetbrains.kotlin.config.CompilerConfiguration
import org.jetbrains.kotlin.descriptors.ClassKind
import org.jetbrains.kotlin.descriptors.DescriptorVisibilities
import org.jetbrains.kotlin.ir.builders.*
import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.expressions.*
import org.jetbrains.kotlin.ir.types.*
import org.jetbrains.kotlin.ir.util.*
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.resolve.jvm.JvmClassName

private const val TOKEN_KEY = "io.heapy.reflekt.portable.token.v1"
private const val SOURCE_KEY = "io.heapy.reflekt.portable.annotations.v1"
private const val SOURCE_FLAGS = "io.heapy.reflekt.portable.sourceFlags.v1"

internal class SavedAnnotation(val id: ClassId, val sourceOnly: Boolean)

/** JVM class literals are resolved from the query class, including metadata the caller never reads. */
internal class PortableJvmTokens(
    private val plugin: IrPluginContext, symbols: CompilerSymbols, private val configuration: CompilerConfiguration,
) {
    private val jvmToken by lazy { symbols.function(PORTABLE_PACKAGE, "generatedJvmToken") }
    private val jvmAncestor by lazy { symbols.function(PORTABLE_PACKAGE, "generatedJvmAncestor") }
    private val readers = mutableMapOf<IrClass, IrSimpleFunction>()

    // A later incremental build can add a query without recompiling the private annotation.
    fun publish(container: IrDeclarationContainer) {
        for (type in container.declarations.filterIsInstance<IrClass>()) {
            if (type.kind == ClassKind.ANNOTATION_CLASS && type.hasPrivateOwner()) {
                plugin.metadataDeclarationRegistrar.addCustomMetadataExtension(type, TOKEN_KEY, byteArrayOf(1))
                readers[type] = tokenReader(type)
            }
            if (type.annotations.isNotEmpty()) publishAnnotations(type)
            publish(type)
        }
    }

    // Older consumers still read the ordered identities from the original key.
    // The companion bytes prove which annotations can disappear from a compileOnly dependency.
    private fun publishAnnotations(type: IrClass) {
        val annotations = type.annotations.map { it.classSymbol.owner }.distinctBy { it.classId }
        val source = ByteArray(annotations.size) { i ->
            if (annotations[i].getJvmAnnotationRetention() == RetentionPolicy.SOURCE) 1 else 0
        }
        if (source.none { it == 1.toByte() }) return
        val ids = annotations.joinToString("\u0000") { requireNotNull(it.classId).asString() }
        plugin.metadataDeclarationRegistrar.addCustomMetadataExtension(type, SOURCE_KEY, ids.encodeToByteArray())
        plugin.metadataDeclarationRegistrar.addCustomMetadataExtension(type, SOURCE_FLAGS, source)
    }

    fun savedAnnotations(type: IrClass): List<SavedAnnotation>? {
        if (type.fileOrNull != null || type.isFromJava()) return null
        val metadata = plugin.metadataDeclarationRegistrar
        val data = metadata.getCustomMetadataExtension(type, SOURCE_KEY) ?: return null
        val names = data.decodeToString().split('\u0000')
        // Missing or malformed retention data never authorizes dropping an unresolved token.
        val source = metadata.getCustomMetadataExtension(type, SOURCE_FLAGS)?.takeIf { flags ->
            flags.size == names.size && flags.all { it.toInt() in 0..1 }
        }
        return names.mapIndexed { i, name -> SavedAnnotation(ClassId.fromString(name), source?.get(i) == 1.toByte()) }
    }

    fun restore(file: IrFile, offset: Int, root: IrClass, annotations: List<SavedAnnotation>): List<IrClass> {
        val finder = plugin.finderForSource(file)
        val mode = configuration.get(modeKey, Mode.HYBRID)
        return annotations.mapNotNull { annotation ->
            val type = finder.findClass(annotation.id)?.owner
            if (type?.kind == ClassKind.ANNOTATION_CLASS) return@mapNotNull type
            val target = "${annotation.id.asSingleFqName()} on ${root.fqNameWhenAvailable}"
            val prefix = "Reflekt $mode: catalogOf"
            if (type == null && annotation.sourceOnly && mode != Mode.STRICT) {
                configuration.reportPortable(file, offset,
                    "$prefix omits unavailable SOURCE annotation $target. Add the marker to the consumer classpath to include it.",
                    CompilerMessageSeverity.WARNING)
            } else {
                configuration.reportPortable(file, offset, "$prefix cannot resolve $target as an annotation")
            }
            null
        }
    }

    private fun tokenReader(type: IrClass): IrSimpleFunction {
        val holder = plugin.annotationHolder(type, "ReflektPortableToken")
        val method = plugin.reader(holder, "read", plugin.irBuiltIns.kClassClass.starProjectedType)
        val file = type.fileOrNull ?: return method
        holder.visibility = DescriptorVisibilities.INTERNAL
        method.body = DeclarationIrBuilder(plugin, method.symbol).irBlockBody { +irReturn(portableLiteral(type)) }
        file.declarations += holder
        return method
    }

    private fun annotationReader(type: IrClass): IrSimpleFunction? {
        readers[type]?.let { return it }
        if (type.fileOrNull != null || type.isFromJava()) return null
        plugin.metadataDeclarationRegistrar.getCustomMetadataExtension(type, TOKEN_KEY) ?: return null
        return readers.getOrPut(type) { tokenReader(type) }
    }

    fun read(builder: IrBuilderWithScope, file: IrFile, root: IrClass, type: IrClass): IrExpression? {
        val restricted = type.hasPrivateOwner(file) { if (it.fileOrNull !== file) plugin.recordLookup(it, file) }
        if (!restricted && !type.blockedByModule()) return null
        if (type.kind == ClassKind.ANNOTATION_CLASS) annotationReader(type)?.let { return builder.irCall(it) }
        if (type.kind == ClassKind.CLASS) {
            val depth = generateSequence(root) { it.superClass }.indexOf(type)
            if (depth > 0) return builder.irCall(jvmAncestor).apply {
                arguments[0] = builder.portableLiteral(root)
                arguments[1] = builder.irInt(depth)
            }
        }
        val name = JvmClassName.byClassId(requireNotNull(type.classId)).internalName.replace('/', '.')
        builder.reportLookup(file, root, name)
        return builder.irCall(jvmToken).apply {
            typeArguments[0] = root.symbol.starProjectedType
            arguments[0] = builder.irString(name)
        }
    }

    // A public class in a non-exported package also fails the JVM's ldc access check.
    private val concealedPackages by lazy {
        val path = configuration.jvmModularRoots.map { it.toPath() }
        val modules = ModuleFinder.compose(ModuleFinder.ofSystem(), ModuleFinder.of(*path.toTypedArray()))
        modules.findAll().flatMapTo(mutableSetOf()) {
            val module = it.descriptor()
            if (module.isAutomatic) emptySet()
            else module.packages() - module.exports().filterNot { it.isQualified }.map { it.source() }.toSet()
        }
    }

    private fun IrClass.blockedByModule(): Boolean =
        isFromJava() && getPackageFragment().packageFqName.asString() in concealedPackages

    private fun IrBuilderWithScope.reportLookup(source: IrFile, root: IrClass, name: String) {
        val mode = configuration.get(modeKey, Mode.HYBRID)
        if (mode == Mode.HYBRID) return
        configuration.reportPortable(
            source, startOffset,
            "Reflekt $mode: catalogOf (${root.fqNameWhenAvailable} requires loading inaccessible JVM type $name by name)",
            if (mode == Mode.STRICT) CompilerMessageSeverity.ERROR else CompilerMessageSeverity.INFO,
        )
    }
}
