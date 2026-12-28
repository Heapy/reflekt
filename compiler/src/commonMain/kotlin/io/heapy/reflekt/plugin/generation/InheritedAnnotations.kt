package io.heapy.reflekt.plugin.generation

import io.heapy.reflekt.plugin.analysis.referencesClass
import io.heapy.reflekt.plugin.symbols.CompilerSymbols
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.backend.jvm.InlineClassAbi
import org.jetbrains.kotlin.backend.jvm.hasMangledParameters
import org.jetbrains.kotlin.backend.jvm.hasMangledReturnType
import org.jetbrains.kotlin.backend.jvm.ir.getJvmNameFromAnnotation
import org.jetbrains.kotlin.backend.jvm.unboxInlineClass
import org.jetbrains.kotlin.builtins.StandardNames
import org.jetbrains.kotlin.builtins.jvm.JavaToKotlinClassMap
import org.jetbrains.kotlin.descriptors.SourceElement
import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.expressions.*
import org.jetbrains.kotlin.ir.types.*
import org.jetbrains.kotlin.ir.util.*
import org.jetbrains.kotlin.ir.util.isNullable
import org.jetbrains.kotlin.load.java.JvmAbi
import org.jetbrains.kotlin.load.kotlin.KotlinJvmBinaryClass
import org.jetbrains.kotlin.load.kotlin.KotlinJvmBinarySourceElement
import org.jetbrains.kotlin.metadata.jvm.deserialization.ClassMapperLite
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.resolve.jvm.JvmClassName
import org.jetbrains.kotlin.types.Variance
import org.jetbrains.org.objectweb.asm.Type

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
    if (!method.isFakeOverride) return annotation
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
    val sites = owner.annotationSites().groupBy { it.name }
    visitBinaryMethods { name, desc ->
        val candidates = sites[name.asString()] ?: return@visitBinaryMethods null
        // A shorter @JvmOverloads bridge can shift later parameter annotations onto omitted slots.
        val site = if (candidates.size == 1) candidates.single().takeIf { it.arity == Type.getArgumentCount(desc) }
            else candidates.singleOrNull { it.matches(desc) }
        if (site == null) return@visitBinaryMethods null
        MemberAnnotations(site) { annotation ->
            if (!annotation.referencesClass { true }) return@MemberAnnotations null
            val copy = annotation.deepCopyWithSymbols(owner)
            copies[annotation] = copy
            ArrayDimensions(plugin, copy)
        }
    }
    return copies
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
) : KotlinJvmBinaryClass.MethodAnnotationVisitor {
    override fun visitAnnotation(classId: ClassId, source: SourceElement) = visitor(-1, classId)
    override fun visitParameterAnnotation(index: Int, classId: ClassId, source: SourceElement) = visitor(index, classId)
    override fun visitAnnotationMemberDefaultValue() = null
    override fun visitEnd() {}

    private fun visitor(index: Int, id: ClassId): KotlinJvmBinaryClass.AnnotationArgumentVisitor? {
        val target = site.target(index) ?: return null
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

private class AnnotationSite(private val function: IrSimpleFunction, private val property: IrProperty? = null) {
    private val accessor = function.correspondingPropertySymbol?.owner
    private val parameters = function.parameters.filter { it.kind != IrParameterKind.DispatchReceiver }
    val arity = parameters.size + if (function.isSuspend) 1 else 0
    val name = (function.getJvmNameFromAnnotation() ?: when {
        function.hasMangledParameters() || function.hasMangledReturnType ->
            InlineClassAbi.mangledNameFor(function, mangleReturnTypes = true, useOldMangleRules = false).asString()
        accessor == null -> function.name.asString()
        accessor.getter == function -> JvmAbi.getterName(accessor.name.asString())
        else -> JvmAbi.setterName(accessor.name.asString())
    }) + if (property == null) "" else "\$annotations"

    fun target(index: Int): IrAnnotationContainer? =
        if (index < 0) property ?: function else parameters.getOrNull(index)

    fun matches(descriptor: String): Boolean {
        // @JvmName can put two distinct Kotlin declarations under the same name and JVM parameters.
        val expected = buildString {
            append('(')
            for (p in parameters) append(p.slotType().unboxInlineClass().argumentDescriptor() ?: return false)
            if (function.isSuspend) append("Lkotlin/coroutines/Continuation;")
            append(')')
            append(when {
                property != null -> "V"
                function.isSuspend -> "Ljava/lang/Object;"
                accessor?.getter != function && function.returnType.isUnit() -> "V"
                else -> function.returnType.eraseTypeParameters().unboxInlineClass().argumentDescriptor() ?: return false
            })
        }
        return descriptor == expected
    }
}

private fun IrType.argumentDescriptor(box: Boolean = false): String? {
    if (isArray()) {
        val component = (this as IrSimpleType).arguments.single() as? IrTypeProjection
        if (component == null || component.variance == Variance.IN_VARIANCE) return "[Ljava/lang/Object;"
        return "[" + (component.type.argumentDescriptor(true) ?: return null)
    }
    val owner = classOrNull?.owner ?: return null
    // A suspend function argument has an extra Continuation slot on the JVM.
    val id = if (isSuspendFunction()) StandardNames.getFunctionClassId(owner.typeParameters.size)
        else owner.classId ?: return null
    if (box || isNullable() || !isPrimitiveType()) {
        val java = JavaToKotlinClassMap.mapKotlinToJava(id.asSingleFqName().toUnsafe())
        if (java != null) return "L" + JvmClassName.byClassId(java).internalName + ";"
    }
    return if (isUnit()) "Lkotlin/Unit;" else ClassMapperLite.mapClass(id.asString())
}
