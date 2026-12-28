package io.heapy.reflekt.plugin.generation

import io.heapy.reflekt.plugin.analysis.argument
import io.heapy.reflekt.plugin.analysis.referencesClass
import io.heapy.reflekt.plugin.symbols.CompilerSymbols
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.descriptors.SourceElement
import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.expressions.*
import org.jetbrains.kotlin.ir.types.IrSimpleType
import org.jetbrains.kotlin.ir.types.isArray
import org.jetbrains.kotlin.ir.types.typeWith
import org.jetbrains.kotlin.ir.util.deepCopyWithSymbols
import org.jetbrains.kotlin.ir.util.parentAsClass
import org.jetbrains.kotlin.load.kotlin.KotlinJvmBinaryClass
import org.jetbrains.kotlin.load.kotlin.KotlinJvmBinarySourceElement
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.resolve.constants.ClassLiteralValue

// K2 drops object-array dimensions while loading defaults from binary annotations.
// Read the class file once per annotation, updating only detached copies of its literals.
internal fun CompilerSymbols.binaryDefault(plugin: IrPluginContext, parameter: IrValueParameter): IrExpression {
    val value = requireNotNull(parameter.defaultValue).expression
    val ctor = parameter.parent as IrConstructor
    val owner = ctor.parentAsClass
    val binary = (owner.source as? KotlinJvmBinarySourceElement)?.binaryClass ?: return value
    if (!value.referencesClass { true }) return value
    val cached = binaryDefaults.getOrPut(owner) {
        val fields = ctor.parameters.associateBy { it.name }
        val copies = mutableMapOf<IrValueParameter, IrExpression>()
        binary.visitBinaryMethods { name, _ ->
            val field = fields[name] ?: return@visitBinaryMethods null
            val expression = field.defaultValue?.expression ?: return@visitBinaryMethods null
            if (!expression.referencesClass { true }) return@visitBinaryMethods null
            val copy = expression.deepCopyWithSymbols(owner)
            copies[field] = copy
            ArrayDimensions(plugin, copy)
        }
        copies
    }
    return cached[parameter] ?: value
}

internal expect fun KotlinJvmBinaryClass.visitBinaryMethods(
    method: (Name, String) -> KotlinJvmBinaryClass.MethodAnnotationVisitor?,
)

// Class-file annotation elements are named and may appear in any order. Only arrays are positional.
internal abstract class BinaryAnnotationVisitor : KotlinJvmBinaryClass.AnnotationArgumentVisitor,
    KotlinJvmBinaryClass.AnnotationArrayArgumentVisitor {
    override fun visitClassLiteral(name: Name?, value: ClassLiteralValue) {}
    override fun visitClassLiteral(value: ClassLiteralValue) {}
    override fun visitAnnotation(name: Name?, classId: ClassId): KotlinJvmBinaryClass.AnnotationArgumentVisitor? = null
    override fun visit(name: Name?, value: Any?) {}
    override fun visit(value: Any?) {}
    override fun visitEnum(name: Name?, enumClassId: ClassId, enumEntryName: Name) {}
    override fun visitEnum(enumClassId: ClassId, enumEntryName: Name) {}
    override fun visitEnd() {}
}

internal class ArrayDimensions(private val plugin: IrPluginContext, private val expression: IrExpression) :
    BinaryAnnotationVisitor(), KotlinJvmBinaryClass.MethodAnnotationVisitor {
    private var index = 0

    private fun child(name: Name?): IrExpression? {
        if (name == null) return expression
        if (expression is IrAnnotation) return expression.argumentMapping[name]
        val call = expression as? IrConstructorCall ?: return null
        return call.symbol.owner.parameters.firstOrNull { it.name == name }?.let { call.argument(it) }
    }

    private fun next() = (expression as? IrVararg)?.elements?.getOrNull(index++) as? IrExpression

    private fun restore(target: IrExpression?, value: ClassLiteralValue) {
        val depth = value.arrayNestedness
        if (depth == 0 || target !is IrClassReference) return
        val array = plugin.irBuiltIns.arrayClass
        var type = target.classType
        if (type.isArray()) {
            if ((type as IrSimpleType).arguments.isNotEmpty()) return
            // Binary Object[] literals can arrive as Array without a component. Rebuild from the JVM rank.
            type = plugin.irBuiltIns.anyType
        }
        repeat(depth) { type = array.typeWith(type) }
        target.classType = type
        target.symbol = array
        target.type = plugin.irBuiltIns.kClassClass.typeWith(type)
    }

    override fun visitAnnotationMemberDefaultValue() = this
    override fun visitClassLiteral(name: Name?, value: ClassLiteralValue) = restore(child(name), value)
    override fun visitClassLiteral(value: ClassLiteralValue) = restore(next(), value)
    override fun visitAnnotation(name: Name?, classId: ClassId) = child(name)?.let { ArrayDimensions(plugin, it) }
    override fun visitAnnotation(classId: ClassId) = next()?.let { ArrayDimensions(plugin, it) }
    override fun visitArray(name: Name?) = child(name)?.let { ArrayDimensions(plugin, it) }
    override fun visitParameterAnnotation(index: Int, classId: ClassId, source: SourceElement) = null
    override fun visitAnnotation(classId: ClassId, source: SourceElement) = null
    override fun visit(value: Any?) { index++ }
    override fun visitEnum(enumClassId: ClassId, enumEntryName: Name) { index++ }
}
