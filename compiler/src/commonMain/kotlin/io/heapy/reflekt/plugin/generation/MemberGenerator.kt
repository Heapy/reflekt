package io.heapy.reflekt.plugin.generation

import io.heapy.reflekt.model.ClassOperation
import io.heapy.reflekt.plugin.CompilerSymbols
import io.heapy.reflekt.plugin.analysis.*
import java.lang.annotation.RetentionPolicy
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.backend.common.lower.DeclarationIrBuilder
import org.jetbrains.kotlin.backend.jvm.ir.getJvmAnnotationRetention
import org.jetbrains.kotlin.descriptors.ClassKind
import org.jetbrains.kotlin.descriptors.DescriptorVisibilities.PRIVATE
import org.jetbrains.kotlin.descriptors.DescriptorVisibilities.PUBLIC
import org.jetbrains.kotlin.ir.builders.*
import org.jetbrains.kotlin.ir.builders.declarations.buildFun
import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.expressions.*
import org.jetbrains.kotlin.ir.expressions.impl.IrRichPropertyReferenceImpl
import org.jetbrains.kotlin.ir.expressions.impl.IrClassReferenceImpl
import org.jetbrains.kotlin.ir.types.*
import org.jetbrains.kotlin.ir.util.*
import org.jetbrains.kotlin.name.Name

/** Emit complete collections only. Partial accessibility must preserve the original reflection call. */
internal class MemberGenerator(private val plugin: IrPluginContext, private val symbols: CompilerSymbols) {
    private val hierarchy = TypeAnalyzer(plugin)
    private val typeOf = symbols.typeOf
    val parents = ParentGenerator(plugin, symbols, hierarchy)
    private val checkedCast by lazy { symbols.helper("checkedCast") }
    private val failure by lazy { symbols.helper("invocationFailure") }
    private val provider by lazy { symbols.runtime("ReflektIndex").symbol }
    private val guards = mutableMapOf<Triple<IrClass, IrClass, IrType>, IrSimpleFunction>()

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
        when (operation) {
            ClassOperation.STAR_PROJECTED_TYPE -> token(owner.symbol.starProjectedType)
            ClassOperation.TYPE_PARAMETERS -> if (owner.typeParameters.isEmpty()) collection(call, emptyList()) else null
            ClassOperation.SUPERTYPES, ClassOperation.ALL_SUPERTYPES,
            ClassOperation.SUPERCLASSES, ClassOperation.ALL_SUPERCLASSES ->
                parents.lower(this, parent, owner, operation, genericToken)
            ClassOperation.ANNOTATIONS -> if (owner.isExternal || owner.kind == ClassKind.ANNOTATION_CLASS) null
                else annotations(this, parent, owner)
            ClassOperation.NESTED_CLASSES, ClassOperation.SEALED_SUBCLASSES -> {
                val classes = hierarchy.relatedClasses(owner, operation) ?: return null
                collection(call, classes.map { reference(it) })
            }
            ClassOperation.COMPANION_OBJECT, ClassOperation.COMPANION_OBJECT_INSTANCE -> companion(owner, call, operation)
            else -> callables(owner, parent, operation, call, singleName)
        }
    }

    private fun IrBuilderWithScope.reference(type: IrClass) = IrClassReferenceImpl(startOffset, endOffset,
        plugin.irBuiltIns.kClassClass.typeWith(type.symbol.starProjectedType), type.symbol, type.symbol.starProjectedType)

    private fun IrBuilderWithScope.token(type: IrType) = irCall(typeOf).apply { typeArguments[0] = type }

    private fun IrBuilderWithScope.companion(owner: IrClass, call: IrCall?, operation: ClassOperation): IrExpression? {
        val companion = owner.declarations.filterIsInstance<IrClass>().singleOrNull { it.isCompanion }
            ?: return irNull(call?.type ?: plugin.irBuiltIns.anyNType)
        if (companion.visibility != PUBLIC) return null
        return if (operation == ClassOperation.COMPANION_OBJECT) reference(companion)
            else irGetObjectValue(companion.defaultType, companion.symbol)
    }

    private fun IrBuilderWithScope.callables(
        owner: IrClass, parent: IrDeclarationParent, operation: ClassOperation, call: IrCall?, singleName: String?,
    ): IrExpression? {
        val selection = analyzeCallables(owner, operation, singleName) ?: return null
        val values = selection.declarations.map { declaration ->
            when (declaration) {
                is IrProperty -> property(this, parent, declaration) ?: return null
                is IrFunction -> callable(plugin, parent, declaration)
                else -> error("Unsupported declaration in callable selection")
            }
        }
        return if (selection.single) values.single() else collection(call, values)
    }

    fun annotations(builder: IrBuilderWithScope, parent: IrDeclarationParent, source: IrAnnotationContainer): IrExpression? = with(builder) {
        var optional = false
        val element = plugin.irBuiltIns.annotationType
        val instances = source.annotations.mapNotNull { annotation ->
            val type = annotation.classSymbol.owner
            if (!type.isRuntimeAnnotation()) return@mapNotNull null
            if (type.visibility != PUBLIC || type.isFromJava()) return null
            val ctor = type.primaryConstructor ?: return null
            val call = irCallConstructor(ctor.symbol, emptyList()).apply {
                ctor.parameters.forEachIndexed { index, parameter ->
                    arguments[index] = annotation.argumentMapping[parameter.name]?.deepCopyWithSymbols(parent)
                }
            }
            val instance = boundedPayload(plugin, parent, call)
            if (!type.mayBeMissing(parent)) instance else {
                optional = true
                optionalValue(this, parent, type, instance, element, share = annotation.argumentMapping.isEmpty())
            }
        }
        return literalList(plugin, symbols, element, instances, optional, parent)
    }

    /** Bound stack map growth by isolating optional values outside the caller's vararg and registration code. */
    fun optionalValue(
        builder: IrBuilderWithScope, parent: IrDeclarationParent, marker: IrClass, value: IrExpression, result: IrType,
        share: Boolean = true,
    ): IrExpression = with(builder) {
        val fallback = irNull(result.makeNullable())
        val owner = generateSequence(parent) { (it as? IrDeclaration)?.parent }.filterIsInstance<IrClass>().firstOrNull()
        if (owner == null || owner.superTypes.none { it.classOrNull == provider }) {
            return isolate(symbols, parent, marker, value, fallback)
        }
        fun helper(): IrSimpleFunction {
            val method = plugin.irFactory.buildFun {
                name = Name.identifier("annotation" + owner.declarations.size)
                returnType = fallback.type
                visibility = PRIVATE
            }.apply { this.parent = owner }
            method.body = DeclarationIrBuilder(plugin, method.symbol).irBlockBody {
                +irReturn(isolate(symbols, method, marker, value.patchDeclarationParents(method), fallback))
            }
            owner.declarations.add(method)
            return method
        }
        // Constructor arguments belong to the individual annotation use.
        val method = if (share) guards.getOrPut(Triple(owner, marker, result)) { helper() } else helper()
        irCall(method)
    }

    // The key carries the backend's owner and JVM signature. The exposed KProperty has no fixed arity.
    private fun IrBuilderWithScope.contextPropertyKey(
        parent: IrDeclarationParent, prop: IrProperty, getter: IrSimpleFunction,
    ): IrExpression = irBlock {
        val descriptor = symbols.callableReference
        val key = irTemporary(irAs(callable(plugin, parent, getter), descriptor.defaultType))
        +irCallConstructor(symbols.propertyKey(prop.isVar), emptyList()).apply {
            arguments[0] = irCall(symbols.method(descriptor, "getOwner")).apply { arguments[0] = irGet(key) }
            arguments[1] = irString(prop.name.asString())
            arguments[2] = irCall(symbols.method(descriptor, "getSignature")).apply { arguments[0] = irGet(key) }
        }
    }

    private fun propertyClass(arity: Int, mutable: Boolean) = with(plugin.irBuiltIns) {
        when (arity) {
            0 -> if (!mutable) kProperty0Class else kMutableProperty0Class
            1 -> if (!mutable) kProperty1Class else kMutableProperty1Class
            2 -> if (!mutable) kProperty2Class else kMutableProperty2Class
            else -> null
        }
    }

    fun property(builder: IrBuilderWithScope, parent: IrDeclarationParent, prop: IrProperty): IrExpression? = with(builder) {
        val getter = prop.getter ?: return null
        val setter = prop.setter
        if (prop.isVar && setter == null) return null
        if (getter.hasContextSlots()) return contextPropertyKey(parent, prop, getter)
        val ref = propertyClass(getter.parameters.size, setter != null) ?: return null
        return IrRichPropertyReferenceImpl(
            startOffset, endOffset, ref.typeWith(getter.parameters.map { it.type.eraseTypeParameters() } + getter.returnType.eraseTypeParameters()),
            prop.symbol,
            wrapper(plugin, parent, getter, failure, symbols), setter?.let { wrapper(plugin, parent, it, failure, symbols) },
        )
    }

    private fun IrBuilderWithScope.collection(call: IrCall?, values: List<IrExpression>): IrExpression? {
        val element = if (call == null) plugin.irBuiltIns.anyNType else (call.type as? IrSimpleType)?.arguments?.singleOrNull()?.typeOrNull ?: return null
        return literalList(plugin, symbols, element, values)
    }
}

internal fun IrClass.isRuntimeAnnotation() = getJvmAnnotationRetention() == RetentionPolicy.RUNTIME

internal fun IrClass.mayBeMissing(parent: IrDeclarationParent): Boolean =
    fileOrNull == null || fileOrNull !== (parent as? IrDeclaration)?.fileOrNull
