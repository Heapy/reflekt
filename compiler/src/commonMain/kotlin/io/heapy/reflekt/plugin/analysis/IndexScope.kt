package io.heapy.reflekt.plugin.analysis

import io.heapy.reflekt.model.CLASS_IMPLICIT_ANY
import io.heapy.reflekt.model.CLASS_LINK_MEMBERS
import io.heapy.reflekt.model.CLASS_MARKER_INTERFACES
import io.heapy.reflekt.model.ClassOperation
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.backend.jvm.ir.getJvmNameFromAnnotation
import org.jetbrains.kotlin.builtins.StandardNames
import org.jetbrains.kotlin.config.CompilerConfiguration
import org.jetbrains.kotlin.config.outputDirectory
import org.jetbrains.kotlin.descriptors.ClassKind
import org.jetbrains.kotlin.descriptors.DescriptorVisibilities
import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.symbols.IrSymbol
import org.jetbrains.kotlin.ir.types.classOrNull
import org.jetbrains.kotlin.ir.types.isAny
import org.jetbrains.kotlin.ir.util.*
import org.jetbrains.kotlin.load.kotlin.KotlinJvmBinarySourceElement
import org.jetbrains.kotlin.resolve.jvm.JvmClassName

internal enum class IndexOrigin { FILE, MODULE, UNINDEXED, DEPENDENCY }

// Java source can hide an internal function with the same Kotlin name but a different JVM method.
// Until Full 2.5 the Java declaration alone described that intersection.
internal class HiddenMember(
    val member: IrOverridableDeclaration<*>, val javaShadow: IrSimpleFunction? = null,
) {
    fun inheritedBy(type: IrClass, replacement: IrOverridableDeclaration<*>?): HiddenMember? {
        if (replacement == null) return this
        if (javaShadow == null || replacement !is IrSimpleFunction) return null
        return if (replacement.isFakeOverride || type.isFromJava()) HiddenMember(member, replacement) else null
    }
}

// Inspect the Java declaration itself. Its Kotlin ancestor can be a local source class whose
// internal members ordinarily need no parent linkage.
private fun IrDeclaration.hiddenMember(): HiddenMember? {
    if (this !is IrOverridableDeclaration<*> || this is IrSimpleFunction && !isInstanceMethod()) return null
    if (visibility == DescriptorVisibilities.INTERNAL) return HiddenMember(this)
    if (this !is IrSimpleFunction || isFakeOverride || !isFromJava()) return null
    val member = overriddenSymbols.firstOrNull { it.owner.visibility == DescriptorVisibilities.INTERNAL }?.owner
        ?: return null
    val source = member.resolveFakeOverrideMaybeAbstract() ?: member
    val jvmName = source.getJvmNameFromAnnotation()
        ?: if (source.hasAnnotation(StandardNames.FqNames.publishedApi)) source.name.asString() else null
    return if (jvmName == name.asString()) null else HiddenMember(member, this)
}

/** Kotlin IC resolves unchanged declarations from the current compilation's output directory. */
internal class IndexScope(
    private val includes: Set<String>, configuration: CompilerConfiguration, private val plugin: IrPluginContext,
) {
    val lookups = IncrementalLookups(plugin, configuration)
    private val annotations = mutableMapOf<IrFile, AnnotationAccess>()

    fun annotationAccess(file: IrFile) = annotations.getOrPut(file) { AnnotationAccess(plugin, file, this) }

    private val output = configuration.outputDirectory?.absoluteFile?.normalize()?.invariantSeparatorsPath?.plus("/")
    private val prefixes = includes.filter { it.endsWith(".*") }.map { it.dropLast(1) }

    fun included(declaration: IrDeclarationWithName): Boolean {
        if (includes.isEmpty()) return true
        val name = declaration.fqNameWhenAvailable?.asString() ?: return false
        return name in includes || prefixes.any(name::startsWith)
    }

    val parentRows = ParentRows(plugin, this)

    fun indexed(type: IrClass) = included(type) && generateSequence(type) { it.parent as? IrClass }.all(::visible)

    fun origin(type: IrClass, file: IrFile, query: ClassOperation?): IndexOrigin = when {
        !inCurrentModule(type) -> IndexOrigin.DEPENDENCY
        !indexed(type) -> IndexOrigin.UNINDEXED
        // The owner stores the companion's type. Only the companion's own entry supplies the instance.
        query == ClassOperation.COMPANION_OBJECT_INSTANCE &&
            type.companionDeclaration()?.let { visible(it) && included(it) } == false ->
            IndexOrigin.UNINDEXED
        type.fileOrNull === file -> IndexOrigin.FILE
        else -> IndexOrigin.MODULE
    }

    private val linked = mutableMapOf<IrClass, Boolean>()

    fun classModifiers(type: IrClass): Int {
        var bits = type.modifierBits() or type.abstractCreation() or annotationAccess(type.file).classLookup(type)
        if (type.superTypes.isNotEmpty() && type.hasImplicitAny()) bits = bits or CLASS_IMPLICIT_ANY
        if (linksMembers(type)) bits = bits or CLASS_LINK_MEMBERS
        if (hasOnlyMarkerInterfaces(type)) {
            bits = bits or CLASS_MARKER_INTERFACES
        }
        return bits
    }

    fun hasOnlyMarkerInterfaces(type: IrClass): Boolean =
        type.superTypes.size > 1 && type.superTypes.all { it.classOrNull?.owner?.markerOrClass() == true }

    // Without a fallback, a compiled marker lets indexed siblings refresh their own rows.
    private fun IrClass.markerOrClass(): Boolean =
        kind != ClassKind.INTERFACE || superTypes.all { it.isAny() } && declarations.none {
            // Private helpers are not inherited and can disappear when K2 reads compiled output.
            (it as? IrDeclarationWithVisibility)?.visibility != DescriptorVisibilities.PRIVATE &&
                (it is IrProperty || it is IrSimpleFunction && !it.isFakeOverride && it.isInstanceMethod())
        }

    /** A local intermediate class does not make the methods of its external ancestors stable. */
    fun linksMembers(type: IrClass): Boolean = linked.getOrPut(type) {
        type.superTypes.any { edge ->
            val owner = edge.classOrNull?.owner ?: return@any false
            // User Java libraries can be replaced just like Kotlin libraries. java.* belongs to the platform.
            val platform = owner.isFromJava() && owner.fqNameWhenAvailable?.asString()?.startsWith("java.") == true
            !edge.isAny() && !platform && (!inCurrentModule(owner) || linksMembers(owner))
        }
    }

    private val internals = mutableMapOf<IrClass, List<HiddenMember>>()

    // Full sees internal members across module boundaries. K2 can omit those fake overrides,
    // including @PublishedApi and @JvmName declarations. Keep a public override when one exists.
    fun missingInternals(type: IrClass): List<HiddenMember> {
        if (!linksMembers(type)) return emptyList()
        val parent = type.superClass ?: return emptyList()
        val candidates = internals.getOrPut(parent) {
            val inherited = missingInternals(parent)
            // A binary Java subclass can carry internal fake overrides from a Kotlin grandparent.
            if (inCurrentModule(parent)) return@getOrPut inherited
            buildList {
                addAll(inherited)
                for (member in parent.declarations) member.hiddenMember()?.let(::add)
            }
        }
        if (candidates.isEmpty()) return candidates
        val overrides = type.overridingDeclarations()
        return candidates.mapNotNull { it.inheritedBy(type, overrides[(it.javaShadow ?: it.member).symbol]) }
    }

    private fun IrClass.overridingDeclarations(): Map<IrSymbol, IrOverridableDeclaration<*>> = buildMap {
        for (row in declarations) {
            if (row !is IrOverridableDeclaration<*>) continue
            for (symbol in row.overriddenSymbols) put(symbol, row)
        }
    }

    fun inCurrentModule(type: IrClass): Boolean {
        if (type.fileOrNull != null) return true
        val root = output ?: return false
        val binary = (type.source as? KotlinJvmBinarySourceElement)?.binaryClass ?: return false
        // A separate classpath directory or JAR can be nested under the output directory.
        if (!binary.location.startsWith(root)) return false
        return binary.location == "$root${JvmClassName.byClassId(binary.classId).internalName}.class"
    }

    fun visible(type: IrClass): Boolean = type.visibility == DescriptorVisibilities.PUBLIC && type.kind != ClassKind.ENUM_ENTRY
}
