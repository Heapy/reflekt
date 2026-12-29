package io.heapy.reflekt.plugin.generation

import io.heapy.reflekt.plugin.analysis.AnnotationSite
import io.heapy.reflekt.plugin.analysis.isOmittedAccessor
import io.heapy.reflekt.plugin.analysis.referencesClass
import io.heapy.reflekt.plugin.symbols.CompilerSymbols
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.descriptors.SourceElement
import org.jetbrains.kotlin.incremental.LocalFileKotlinClass
import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.expressions.*
import org.jetbrains.kotlin.ir.util.*
import org.jetbrains.kotlin.load.java.JvmAbi
import org.jetbrains.kotlin.load.kotlin.KotlinJvmBinaryClass
import org.jetbrains.kotlin.load.kotlin.KotlinJvmBinarySourceElement
import org.jetbrains.kotlin.load.kotlin.header.KotlinClassHeader
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.resolve.jvm.JvmClassName
import org.jetbrains.org.objectweb.asm.Type
import java.io.File
import java.util.zip.ZipFile

// When receiver metadata is empty K2 reads JVM parameter zero. A context parameter can occupy
// that slot. Confirm the extension slot in the declaring binary before copying those annotations.
internal fun CompilerSymbols.annotationValues(source: IrAnnotationContainer): List<IrAnnotation> {
    val values = source.annotations
    if (values.isEmpty()) return values
    if (source.isOmittedAccessor()) return emptyList()
    if (source !is IrValueParameter || source.kind != IrParameterKind.ExtensionReceiver) return values
    val method = source.parent as? IrSimpleFunction ?: return values
    if (method.parameters.none { it.kind == IrParameterKind.Context }) return values
    val original = method.resolveFakeOverrideMaybeAbstract() ?: return values
    val binary = (original.parentClassOrNull?.source as? KotlinJvmBinarySourceElement)?.binaryClass ?: return values
    val receiver = original.parameters.firstOrNull { it.kind == IrParameterKind.ExtensionReceiver } ?: return values
    val present = annotatedReceivers.getOrPut(receiver) {
        binary.hasReceiverAnnotations(original, receiver)
    }
    return if (present) values else emptyList()
}

private fun KotlinJvmBinaryClass.hasReceiverAnnotations(method: IrSimpleFunction, receiver: IrValueParameter): Boolean {
    val site = AnnotationSite(method)
    var present = true
    visitBinaryMethods { name, descriptor ->
        if (site.name != name.asString() || !site.matches(descriptor)) return@visitBinaryMethods null
        present = false
        MemberAnnotations(site, { present = true; null }, receiver)
    }
    return present
}

// A fake override has copies of the declaring method's annotations. K2 drops the array
// rank of explicit class literals when the declaring file was compiled in an earlier round.
internal fun CompilerSymbols.binaryArgument(
    plugin: IrPluginContext, target: IrAnnotationContainer, annotation: IrAnnotation,
): IrAnnotation {
    if (!annotation.referencesClass { true }) return annotation
    val method = when (target) {
        is IrSimpleFunction -> target
        is IrProperty -> target.getter
        is IrValueParameter -> target.parent as? IrSimpleFunction
        else -> null
    } ?: return annotation
    val original = method.resolveFakeOverrideMaybeAbstract() ?: return annotation
    val owner = original.parentClassOrNull ?: return annotation
    val binary = (owner.source as? KotlinJvmBinarySourceElement)?.binaryClass ?: return annotation
    val source = when (target) {
        is IrProperty -> original.correspondingPropertySymbol?.owner
        is IrValueParameter -> original.parameters.getOrNull(target.indexInParameters)
        else -> original
    } ?: return annotation
    val position = target.annotations.ordinal(annotation)
    val declared = source.annotation(annotation.classSymbol.owner.classId ?: return annotation, position) ?: return annotation
    val copies = binaryArguments.getOrPut(owner) { binary.readArguments(plugin, owner) }
    return copies[declared] ?: annotation
}

private fun List<IrAnnotation>.ordinal(item: IrAnnotation): Int {
    var position = 0
    for (annotation in this) {
        if (annotation === item) break
        if (annotation.classSymbol == item.classSymbol) position++
    }
    return position
}

private fun IrAnnotationContainer.annotation(id: ClassId, ordinal: Int): IrAnnotation? {
    var position = 0
    for (item in annotations) if (item.classSymbol.owner.classId == id && position++ == ordinal) return item
    return null
}

private fun KotlinJvmBinaryClass.readArguments(
    plugin: IrPluginContext, owner: IrClass,
): Map<IrAnnotation, IrAnnotation> {
    val copies = mutableMapOf<IrAnnotation, IrAnnotation>()
    val sites = owner.annotationSites()
    fun collect(binary: KotlinJvmBinaryClass, declarations: List<AnnotationSite>) {
        binary.visitSites(declarations) { annotation ->
            if (annotation in copies || !annotation.referencesClass { true }) return@visitSites null
            val copy = annotation.deepCopyWithSymbols(owner)
            copies[annotation] = copy
            ArrayDimensions(plugin, copy)
        }
    }
    collect(this, sites)
    if (owner.isInterface) {
        // Only property annotations can move. Getters and other interface methods keep their own sites.
        val properties = sites.filter { it.property != null }
        val missing = properties.any { site ->
            site.property?.annotations.orEmpty().any { it !in copies && it.referencesClass { true } }
        }
        if (missing) defaultImpls()?.let { collect(it, properties) }
    }
    return copies
}

private fun KotlinJvmBinaryClass.defaultImpls(): KotlinJvmBinaryClass? {
    // Stay beside the selected class in the same JAR or IC output, even with duplicate dependencies.
    if (!location.endsWith(".class")) return null
    val sibling = location.removeSuffix(".class") + JvmAbi.DEFAULT_IMPLS_SUFFIX + ".class"
    val file = File(sibling)
    val contents = when {
        File(location).isFile -> if (file.isFile) file.readBytes() else return null
        "!/" in sibling -> {
            val jar = File(sibling.substringBeforeLast("!/"))
            if (!jar.isFile) return null
            ZipFile(jar).use { zip ->
                val entry = zip.getEntry(sibling.substringAfterLast("!/")) ?: return null
                zip.getInputStream(entry).use { it.readBytes() }
            }
        }
        else -> return null
    }
    val expected = JvmClassName.byClassId(classId).internalName + JvmAbi.DEFAULT_IMPLS_SUFFIX
    return LocalFileKotlinClass.create(file, contents, classHeader.metadataVersion)?.takeIf {
        it.classHeader.kind == KotlinClassHeader.Kind.SYNTHETIC_CLASS && JvmClassName.byClassId(it.classId).internalName == expected
    }
}

private fun KotlinJvmBinaryClass.visitSites(
    declarations: List<AnnotationSite>, element: (IrAnnotation) -> ArrayDimensions?,
) {
    val sites = declarations.groupBy { it.name }
    visitBinaryMethods { name, desc ->
        val candidates = sites[name.asString()] ?: return@visitBinaryMethods null
        // A shorter @JvmOverloads bridge can shift later parameter annotations onto omitted slots.
        val site = if (candidates.size == 1) candidates.single().takeIf { it.arity == Type.getArgumentCount(desc) }
            else candidates.singleOrNull { it.matches(desc) }
        site?.let { MemberAnnotations(it, element) }
    }
}

private fun IrClass.annotationSites(): List<AnnotationSite> = buildList {
    for (declaration in this@annotationSites.declarations) when (declaration) {
        is IrSimpleFunction -> if (!declaration.isFakeOverride) add(AnnotationSite(declaration))
        is IrProperty -> if (!declaration.isFakeOverride) {
            declaration.getter?.let {
                add(AnnotationSite(it, declaration))
                add(AnnotationSite(it))
            }
            declaration.setter?.let { add(AnnotationSite(it)) }
        }
    }
}

private class MemberAnnotations(
    private val site: AnnotationSite, private val element: (IrAnnotation) -> ArrayDimensions?,
    private val parameter: IrValueParameter? = null,
) : KotlinJvmBinaryClass.MethodAnnotationVisitor {
    override fun visitAnnotation(classId: ClassId, source: SourceElement) = visitor(-1, classId)
    override fun visitParameterAnnotation(index: Int, classId: ClassId, source: SourceElement) = visitor(index, classId)
    override fun visitAnnotationMemberDefaultValue() = null
    override fun visitEnd() {}

    private fun visitor(index: Int, id: ClassId): KotlinJvmBinaryClass.AnnotationArgumentVisitor? {
        val target = site.target(index) ?: return null
        if (parameter != null && target !== parameter) return null
        val direct = target.annotation(id, 0)
        if (direct != null) return element(direct)
        // K2 expands repeatables in IR. The JVM stores them in the container's value array.
        if (target.annotations.size < 2) return null
        return object : BinaryAnnotationVisitor() {
            private var position = 0
            override fun visitArray(name: Name?) = if (name?.asString() == "value") this else null
            override fun visitAnnotation(classId: ClassId) = target.annotation(classId, position++)?.let(element)
        }
    }
}

internal fun IrSimpleFunction.definedIn(methods: Map<String, List<String>>): Boolean {
    val method = AnnotationSite(this)
    return methods[method.name].orEmpty().any(method::matches)
}
