package io.heapy.reflekt.plugin.generation

import io.heapy.reflekt.ClassOperation
import io.heapy.reflekt.plugin.CompilerSymbols
import io.heapy.reflekt.plugin.analysis.*
import java.lang.annotation.RetentionPolicy
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.backend.jvm.ir.getJvmAnnotationRetention
import org.jetbrains.kotlin.descriptors.ClassKind
import org.jetbrains.kotlin.descriptors.DescriptorVisibilities.PUBLIC
import org.jetbrains.kotlin.descriptors.Modality
import org.jetbrains.kotlin.ir.builders.*
import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.expressions.*
import org.jetbrains.kotlin.ir.expressions.impl.IrRichPropertyReferenceImpl
import org.jetbrains.kotlin.ir.expressions.impl.IrClassReferenceImpl
import org.jetbrains.kotlin.ir.types.*
import org.jetbrains.kotlin.ir.util.*

/** Emit complete collections only. Partial accessibility must preserve the original reflection call. */
internal class MemberGenerator(private val plugin: IrPluginContext, symbols: CompilerSymbols) {
    private val hierarchy = TypeAnalyzer(plugin)
    private val listOf = symbols.listOf
    private val typeOf = symbols.typeOf
    private val checkedCast by lazy { symbols.helper("checkedCast") }

    fun cast(builder: IrBuilderWithScope, owner: IrClass, call: IrCall): IrExpression = with(builder) {
        irCall(checkedCast, call.type).apply {
            typeArguments[0] = owner.symbol.starProjectedType
            arguments[0] = call.arguments[0]
            arguments[1] = call.arguments[1]
        }
    }

    fun lower(
        builder: IrBuilderWithScope,
        parent: IrDeclarationParent,
        owner: IrClass,
        call: IrCall?,
        operation: ClassOperation,
        genericToken: ((IrType) -> IrExpression?)? = null,
        singleName: String? = null,
    ): IrExpression? = with(builder) {
        fun reference(type: IrClass) = IrClassReferenceImpl(startOffset, endOffset,
            plugin.irBuiltIns.kClassClass.typeWith(type.symbol.starProjectedType), type.symbol, type.symbol.starProjectedType)

        fun token(type: IrType) = irCall(typeOf).apply { typeArguments[0] = type }
        if (operation == ClassOperation.STAR_PROJECTED_TYPE) return token(owner.symbol.starProjectedType)
        if (operation == ClassOperation.TYPE_PARAMETERS) {
            if (owner.typeParameters.isNotEmpty()) return null
            return collection(call, emptyList())
        }
        if (operation == ClassOperation.SUPERTYPES || operation == ClassOperation.ALL_SUPERTYPES) {
            if ((owner.typeParameters.isNotEmpty() && genericToken == null) || owner.isInner) return null
            val types = hierarchy.supertypes(owner, operation) ?: return null
            return collection(call, types.map { if (genericToken == null) token(it) else genericToken(it) ?: return null })
        }
        if (operation == ClassOperation.ANNOTATIONS) {
            if (owner.isExternal || owner.kind == ClassKind.ANNOTATION_CLASS) return null
            return annotations(builder, parent, owner)
        }
        if (operation == ClassOperation.SUPERCLASSES || operation == ClassOperation.ALL_SUPERCLASSES) {
            val classes = hierarchy.superclasses(owner, operation) ?: return null
            return collection(call, classes.map(::reference))
        }
        if (operation == ClassOperation.NESTED_CLASSES || operation == ClassOperation.SEALED_SUBCLASSES) {
            val classes = if (operation == ClassOperation.NESTED_CLASSES) {
                owner.declarations.filterIsInstance<IrClass>().filter { it.kind != ClassKind.ENUM_ENTRY }
            } else {
                if (owner.modality != Modality.SEALED) return null
                owner.sealedSubclasses.map { it.owner }
            }
            if (classes.any { it.visibility != PUBLIC }) return null
            return collection(call, classes.map(::reference))
        }
        if (operation == ClassOperation.COMPANION_OBJECT || operation == ClassOperation.COMPANION_OBJECT_INSTANCE) {
            val companion = owner.declarations.filterIsInstance<IrClass>().singleOrNull { it.isCompanion }
                ?: return irNull(call?.type ?: plugin.irBuiltIns.anyNType)
            if (companion.visibility != PUBLIC) return null
            return if (operation == ClassOperation.COMPANION_OBJECT) reference(companion)
                else irGetObjectValue(companion.defaultType, companion.symbol)
        }

        val selection = analyzeCallables(owner, operation, singleName) ?: return null
        val values = selection.declarations.map { declaration ->
            when (declaration) {
                is IrProperty -> property(builder, parent, declaration) ?: return null
                is IrFunction -> callable(plugin, parent, declaration)
                else -> error("Unsupported declaration in callable selection")
            }
        }
        if (selection.single) values.single() else collection(call, values)
    }

    fun annotations(builder: IrBuilderWithScope, parent: IrDeclarationParent, source: IrAnnotationContainer): IrExpression? = with(builder) {
        val instances = source.annotations.mapNotNull { annotation ->
            val type = annotation.classSymbol.owner
            if (type.getJvmAnnotationRetention() != RetentionPolicy.RUNTIME) return@mapNotNull null
            if (type.visibility != PUBLIC || type.isFromJava()) return null
            val ctor = type.primaryConstructor ?: return null
            irCallConstructor(ctor.symbol, emptyList()).apply {
                ctor.parameters.forEachIndexed { index, parameter ->
                    arguments[index] = annotation.argumentMapping[parameter.name]?.deepCopyWithSymbols(parent)
                }
            }
        }
        return irCall(listOf, plugin.irBuiltIns.listClass.typeWith(plugin.irBuiltIns.annotationType)).apply {
            typeArguments[0] = plugin.irBuiltIns.annotationType
            arguments[0] = irVararg(plugin.irBuiltIns.annotationType, instances)
        }
    }

    fun property(builder: IrBuilderWithScope, parent: IrDeclarationParent, prop: IrProperty): IrExpression? = with(builder) {
        val getter = prop.getter ?: return null
        val setter = prop.setter
        if (prop.isVar && setter == null) return null
        val ref = with(plugin.irBuiltIns) {
            when (getter.parameters.size) {
                0 -> if (setter == null) kProperty0Class else kMutableProperty0Class
                1 -> if (setter == null) kProperty1Class else kMutableProperty1Class
                2 -> if (setter == null) kProperty2Class else kMutableProperty2Class
                else -> return null
            }
        }
        return IrRichPropertyReferenceImpl(
            startOffset, endOffset, ref.typeWith(getter.parameters.map { it.type.eraseTypeParameters() } + getter.returnType.eraseTypeParameters()), prop.symbol,
            wrapper(plugin, parent, getter), setter?.let { wrapper(plugin, parent, it) },
        )
    }

    private fun IrBuilderWithScope.collection(call: IrCall?, values: List<IrExpression>): IrExpression? {
        val element = if (call == null) plugin.irBuiltIns.anyNType else (call.type as? IrSimpleType)?.arguments?.singleOrNull()?.typeOrNull ?: return null
        return irCall(listOf, plugin.irBuiltIns.listClass.typeWith(element)).apply {
            typeArguments[0] = element
            arguments[0] = irVararg(element, values)
        }
    }
}
