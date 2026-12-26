package io.heapy.reflekt.plugin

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
import org.jetbrains.kotlin.name.CallableId
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.name.Name

/** Emit complete collections only. Partial accessibility must preserve the original reflection call. */
internal class Members(private val plugin: IrPluginContext) {
    companion object {
        val operations = setOf(
            "members", "declaredMembers", "functions", "declaredFunctions", "primaryConstructor", "constructors",
            "memberProperties", "declaredMemberProperties", "memberFunctions", "declaredMemberFunctions",
            "memberExtensionProperties", "declaredMemberExtensionProperties",
            "memberExtensionFunctions", "declaredMemberExtensionFunctions",
            "annotations", "typeParameters", "starProjectedType", "supertypes", "allSupertypes",
            "superclasses", "allSuperclasses", "nestedClasses", "sealedSubclasses", "companionObject", "companionObjectInstance",
        )
    }

    private val listOf by lazy {
        plugin.finderForBuiltins().findFunctions(CallableId(FqName("kotlin.collections"), Name.identifier("listOf")))
            .single { it.owner.parameters.singleOrNull()?.varargElementType != null }
    }

    private val typeOf by lazy {
        plugin.finderForBuiltins().findFunctions(CallableId(FqName("kotlin.reflect"), Name.identifier("typeOf"))).single()
    }

    private val checkedCast by lazy {
        plugin.finderForBuiltins().findFunctions(CallableId(FqName("io.heapy.reflekt"), Name.identifier("checkedCast"))).single()
    }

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
        operation: String,
        genericToken: ((IrType) -> IrExpression?)? = null,
        singleName: String? = null,
    ): IrExpression? = with(builder) {
        fun reference(type: IrClass) = IrClassReferenceImpl(startOffset, endOffset,
            plugin.irBuiltIns.kClassClass.typeWith(type.symbol.starProjectedType), type.symbol, type.symbol.starProjectedType)

        fun token(type: IrType) = irCall(typeOf).apply { typeArguments[0] = type }
        if (operation == "starProjectedType") return token(owner.symbol.starProjectedType)
        if (operation == "typeParameters") {
            if (owner.typeParameters.isNotEmpty()) return null
            return collection(call, emptyList())
        }
        if (operation == "supertypes" || operation == "allSupertypes") {
            if ((owner.typeParameters.isNotEmpty() && genericToken == null) || owner.isInner) return null
            val types = linkedSetOf<IrType>()
            fun visit(type: IrClass, arguments: List<IrType>): Boolean {
                val parents = type.superTypes.map { it.substitute(type.typeParameters, arguments) }
                for (superType in parents) {
                    val parentClass = superType.classOrNull?.owner ?: return false
                    if (parentClass.visibility != PUBLIC || parentClass.isInner) return false
                    if (types.add(superType) && operation == "allSupertypes") {
                        val args = (superType as IrSimpleType).arguments.map { it.typeOrNull ?: return false }
                        if (!visit(parentClass, args)) return false
                    }
                }
                if (type.symbol != plugin.irBuiltIns.anyClass && parents.none { it.classOrNull?.owner?.kind == ClassKind.CLASS }) {
                    types += plugin.irBuiltIns.anyType
                }
                return true
            }
            if (!visit(owner, owner.typeParameters.map { it.defaultType })) return null
            return collection(call, types.map { if (genericToken == null) token(it) else genericToken(it) ?: return null })
        }
        if (operation == "annotations") {
            if (owner.isExternal || owner.kind == ClassKind.ANNOTATION_CLASS) return null
            return annotations(builder, parent, owner)
        }
        if (operation == "superclasses" || operation == "allSuperclasses") {
            val classes = linkedSetOf<IrClass>()
            fun visit(type: IrClass) {
                val parents = type.superTypes.mapNotNull { it.classOrNull?.owner }
                for (superclass in parents) {
                    if (classes.add(superclass) && operation == "allSuperclasses") visit(superclass)
                }
                // KClass includes Any as the implicit class parent when IR lists interfaces alone.
                if (type.symbol != plugin.irBuiltIns.anyClass && parents.none { it.kind == ClassKind.CLASS }) {
                    classes += plugin.irBuiltIns.anyClass.owner
                }
            }
            visit(owner)
            if (classes.any { it.visibility != PUBLIC }) return null
            return collection(call, classes.map(::reference))
        }
        if (operation == "nestedClasses" || operation == "sealedSubclasses") {
            val classes = if (operation == "nestedClasses") {
                owner.declarations.filterIsInstance<IrClass>().filter { it.kind != ClassKind.ENUM_ENTRY }
            } else {
                if (owner.modality != Modality.SEALED) return null
                owner.sealedSubclasses.map { it.owner }
            }
            if (classes.any { it.visibility != PUBLIC }) return null
            return collection(call, classes.map(::reference))
        }
        if (operation == "companionObject" || operation == "companionObjectInstance") {
            val companion = owner.declarations.filterIsInstance<IrClass>().singleOrNull { it.isCompanion }
                ?: return irNull(call?.type ?: plugin.irBuiltIns.anyNType)
            if (companion.visibility != PUBLIC) return null
            return if (operation == "companionObject") reference(companion)
                else irGetObjectValue(companion.defaultType, companion.symbol)
        }

        if (owner.typeParameters.isNotEmpty() || owner.isInner || owner.isValue ||
            owner.kind != ClassKind.CLASS || owner.visibility != PUBLIC) return null
        val declared = operation.startsWith("declared")
        val extension = operation.contains("Extension")
        val combined = operation in setOf("members", "declaredMembers")
        val values = mutableListOf<IrExpression>()
        if (operation == "primaryConstructor" || operation == "constructors") {
            if (owner.modality == Modality.ABSTRACT || owner.modality == Modality.SEALED) return null
            if (operation == "primaryConstructor") {
                val constructor = owner.primaryConstructor ?: return null
                if (constructor.visibility != PUBLIC) return null
                return callable(plugin, parent, constructor)
            }
            for (ctor in owner.constructors) {
                if (ctor.visibility != PUBLIC) return null
                values += callable(plugin, parent, ctor)
            }
        }
        if (combined || operation.endsWith("Properties")) {
            for (prop in owner.declarations.filterIsInstance<IrProperty>()) {
                if (declared && prop.isFakeOverride) continue
                if (singleName != null && prop.name.asString() != singleName) continue
                val getter = prop.getter ?: return null
                val hasReceiver = getter.parameters.any { it.kind == IrParameterKind.ExtensionReceiver }
                if (!combined && hasReceiver != extension) continue
                if (getter.visibility != PUBLIC || prop.isDelegated || (prop.isVar && prop.setter?.visibility != PUBLIC) ||
                    getter.parameters.any { it.kind == IrParameterKind.Context }) return null
                values += property(builder, parent, prop) ?: return null
            }
        }
        if (combined || operation.endsWith("Functions") || operation == "functions") {
            val includeAll = combined || operation == "functions" || operation == "declaredFunctions"
            for (fn in owner.declarations.filterIsInstance<IrSimpleFunction>()) {
                if (fn.correspondingPropertySymbol != null || (declared && fn.isFakeOverride)) continue
                if (singleName != null && fn.name.asString() != singleName) continue
                if (fn.parameters.firstOrNull()?.kind != IrParameterKind.DispatchReceiver) continue
                if (!includeAll && fn.parameters.any { it.kind == IrParameterKind.ExtensionReceiver } != extension) continue
                if (fn.visibility != PUBLIC || fn.typeParameters.isNotEmpty() || fn.isSuspend ||
                    fn.parameters.any { it.kind == IrParameterKind.Context }) return null
                values += callable(plugin, parent, fn)
            }
        }
        if (singleName == null) collection(call, values) else values.singleOrNull()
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
