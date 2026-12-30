package io.heapy.reflekt.plugin.generation

import io.heapy.reflekt.model.ClassOperation
import io.heapy.reflekt.model.FUNCTION_CALL_HEADERS
import io.heapy.reflekt.model.FUNCTION_METHOD_ANNOTATIONS
import io.heapy.reflekt.model.FUNCTION_MARKED_RETURN
import io.heapy.reflekt.plugin.symbols.CompilerSymbols
import io.heapy.reflekt.plugin.analysis.*
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.backend.common.lower.DeclarationIrBuilder
import org.jetbrains.kotlin.descriptors.DescriptorVisibilities.PRIVATE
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
internal class MemberGenerator(
    private val plugin: IrPluginContext, private val symbols: CompilerSymbols, private val index: IndexScope,
) {
    private val hierarchy = TypeAnalyzer(plugin)
    private val typeOf = symbols.typeOf
    val parents = ParentGenerator(plugin, symbols, hierarchy)
    private val provider by lazy { symbols.runtime("ReflektIndex").symbol }
    private val guards = mutableMapOf<Triple<IrClass, IrClass, IrType>, IrSimpleFunction>()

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
            ClassOperation.ANNOTATIONS -> if (owner.hasClassAnnotationTable()) annotations(this, parent, owner, call) else null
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
        val companion = owner.companionDeclaration()
            ?: return irNull(call?.type ?: plugin.irBuiltIns.anyNType)
        if (!companion.hasAccessibleCompanionField()) return null
        return if (operation == ClassOperation.COMPANION_OBJECT) reference(companion)
            else irGetObjectValue(companion.defaultType, companion.symbol)
    }

    private fun IrBuilderWithScope.callables(
        owner: IrClass, parent: IrDeclarationParent, operation: ClassOperation, call: IrCall?, singleName: String?,
    ): IrExpression? {
        if (index.requiresParent(owner, operation, singleName)) return null
        val selection = analyzeCallables(owner, operation, singleName) ?: return null
        val values = selection.declarations.map { declaration ->
            when (declaration) {
                is IrProperty -> property(this, parent, declaration) ?: return null
                is IrFunction -> callable(plugin, parent, declaration, symbols, declaration.invocationTarget())
                else -> error("Unsupported declaration in callable selection")
            }
        }
        return if (selection.single) values.single() else collection(call, values)
    }

    fun callerFlags(parent: IrSimpleFunction, target: IrFunction): Int {
        val access = index.annotationAccess(parent.file)
        if (access.needsBoundReturn(target)) return FUNCTION_MARKED_RETURN
        if (!access.needsCallerHeaders(target)) return 0
        // Even a binary-only marker makes Full request the executable's annotations.
        return if (target.annotationDeclaration().hasBinaryAnnotations()) FUNCTION_CALL_HEADERS or FUNCTION_METHOD_ANNOTATIONS
            else FUNCTION_CALL_HEADERS
    }

    fun memberAnnotations(
        builder: IrBuilderWithScope, parent: IrSimpleFunction, sink: IrValueParameter,
        target: IrFunction, source: IrAnnotationContainer,
    ): IrExpression? = with(builder) {
        val access = index.annotationAccess(parent.file)
        val grouped = (!lookupJvmMethodAnnotations || (target as? IrSimpleFunction)?.correspondingPropertySymbol != null) &&
            target.parentClassOrNull?.let(access::needsAnnotationScan) == true
        // A BINARY marker requests a descriptor scan even when no annotation
        // survives the runtime filter. SOURCE markers leave the scan cold.
        val deferred = if (grouped) source.hasBinaryAnnotations() else access.mayInitializeEnum(source)
        if (!deferred) return annotations(this, parent, source)
        val list = plugin.irBuiltIns.listClass.typeWith(plugin.irBuiltIns.annotationType)
        val load = typedSupplier(plugin, parent, list) { fn -> annotations(this, fn, source) } ?: return null
        irCall(symbols.metadataMethod(sink, "deferredAnnotations")).apply {
            arguments[0] = irGet(sink)
            arguments[1] = irBoolean(grouped && !lookupJvmMethodAnnotations)
            arguments[2] = irBoolean(target is IrConstructor)
            arguments[3] = load
        }
    }

    fun annotations(
        builder: IrBuilderWithScope, parent: IrDeclarationParent, declaration: IrAnnotationContainer, callSite: IrCall? = null,
    ): IrExpression? = with(builder) {
        var optional = false
        val element = plugin.irBuiltIns.annotationType
        val instances = symbols.annotationValues(declaration).mapNotNull { annotation ->
            val type = annotation.classSymbol.owner
            if (!type.isRuntimeAnnotation()) return@mapNotNull null
            val file = (parent as? IrFile) ?: (parent as IrDeclaration).file
            val ctor = index.annotationAccess(file).constructor(annotation) ?: return null
            val value = symbols.binaryArgument(plugin, declaration, annotation)
            val call = AnnotationGenerator(plugin, symbols, index, parent, callSite).materialize(this, ctor, value)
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
        val key = irTemporary(irAs(callable(plugin, parent, getter, symbols), descriptor.defaultType))
        +irCallConstructor(symbols.propertyKey(prop.reflectiveSetter() != null), emptyList()).apply {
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
        if (prop.isVar && prop.setter == null) return null
        val setter = prop.reflectiveSetter()
        if (getter.hasContextSlots()) return contextPropertyKey(parent, prop, getter)
        val ref = propertyClass(getter.parameters.size, setter != null) ?: return null
        return IrRichPropertyReferenceImpl(
            startOffset, endOffset, ref.typeWith(getter.parameters.map { it.type.eraseTypeParameters() } + getter.returnType.eraseTypeParameters()),
            prop.referenceTarget(plugin).symbol,
            wrapper(plugin, parent, getter, symbols, checked = true),
            setter?.let { wrapper(plugin, parent, it, symbols, checked = true) },
        )
    }

    private fun IrBuilderWithScope.collection(call: IrCall?, values: List<IrExpression>): IrExpression? {
        val element = if (call == null) plugin.irBuiltIns.anyNType else (call.type as? IrSimpleType)?.arguments?.singleOrNull()?.typeOrNull ?: return null
        return literalList(plugin, symbols, element, values)
    }
}

internal fun IrClass.mayBeMissing(parent: IrDeclarationParent): Boolean =
    fileOrNull == null || fileOrNull !== (parent as? IrDeclaration)?.fileOrNull
