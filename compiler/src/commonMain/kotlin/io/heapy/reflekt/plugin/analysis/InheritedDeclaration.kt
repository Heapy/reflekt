package io.heapy.reflekt.plugin.analysis

import org.jetbrains.kotlin.backend.jvm.InlineClassAbi
import org.jetbrains.kotlin.backend.jvm.hasMangledParameters
import org.jetbrains.kotlin.backend.jvm.hasMangledReturnType
import org.jetbrains.kotlin.backend.jvm.ir.getJvmNameFromAnnotation
import org.jetbrains.kotlin.backend.jvm.unboxInlineClass
import org.jetbrains.kotlin.builtins.StandardNames
import org.jetbrains.kotlin.builtins.jvm.JavaToKotlinClassMap
import org.jetbrains.kotlin.descriptors.Modality
import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.types.*
import org.jetbrains.kotlin.ir.util.*
import org.jetbrains.kotlin.ir.util.isNullable
import org.jetbrains.kotlin.load.java.JvmAbi
import org.jetbrains.kotlin.metadata.jvm.deserialization.ClassMapperLite
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.StandardClassIds
import org.jetbrains.kotlin.resolve.jvm.JvmClassName
import org.jetbrains.kotlin.types.Variance

// The DevKit target selects the matching Full semantics even when Gradle supplies a newer stdlib.
internal expect val lookupJvmMethodAnnotations: Boolean

internal expect val substituteDeclarationVariance: Boolean

// A Java edge can make T flexible before it reaches a Kotlin declaration.
// Keep the original arguments on every edge until their origin is known.
internal fun IrClass.inheritancePath(owner: IrClass): List<IrSimpleType>? {
    val visited = mutableSetOf<IrClass>()
    fun path(child: IrClass): List<IrSimpleType>? {
        if (!visited.add(child)) return null
        for (edge in child.superTypes) {
            val parent = edge.classOrNull?.owner ?: continue
            if (edge !is IrSimpleType) continue
            if (parent == owner) return listOf(edge)
            val rest = path(parent) ?: continue
            return listOf(edge) + rest
        }
        return null
    }
    return path(this)
}

// A fake override already carries the winning return type. Match it after substituting
// the parent edge to distinguish equal JVM descriptors such as List<Any> and List<String>.
internal tailrec fun IrSimpleFunction.inheritedDeclaration(): IrSimpleFunction? {
    if (!isFakeOverride || overriddenSymbols.isEmpty()) return this
    // A single immediate parent can itself merge several declarations. Follow each
    // fake override to preserve its covariant choice instead of taking the first leaf.
    if (overriddenSymbols.size == 1) return overriddenSymbols.single().owner.inheritedDeclaration()
    val winner = overriddenSymbols.firstOrNull {
        val candidate = it.owner
        val owner = candidate.parentAsClass
        val edge = parentAsClass.superTypes.firstOrNull { type -> type.classOrNull == owner.symbol } as? IrSimpleType
        val arguments = edge?.arguments?.map { projection -> projection.typeOrNull ?: return@firstOrNull false }
        arguments != null && candidate.returnType.substitute(
            owner.typeParameters + candidate.typeParameters, arguments + typeParameters.map { p -> p.defaultType },
        ) == returnType
    } ?: return resolveFakeOverrideMaybeAbstract()
    return winner.owner.inheritedDeclaration()
}

// A var can implement a val. K2 copies the var's annotations, but Full 2.5 uses
// the winning declaration for both property annotations and setter availability.
private fun IrProperty.reflectiveDeclaration(): IrProperty =
    if (lookupJvmMethodAnnotations && isFakeOverride)
        getter?.inheritedDeclaration()?.correspondingPropertySymbol?.owner ?: this
    else this

internal fun IrProperty.reflectiveSetter(): IrSimpleFunction? = setter?.takeIf { reflectiveDeclaration().isVar }

// JVM lookup searches the class hierarchy before interfaces, even for an abstract method.
private tailrec fun IrSimpleFunction.classDeclaration(): IrSimpleFunction? {
    if (!isFakeOverride) return takeUnless { parentAsClass.isInterface }
    val parent = overriddenSymbols.firstOrNull { !it.owner.parentAsClass.isInterface } ?: return null
    return parent.owner.classDeclaration()
}

internal fun IrSimpleFunction.classImplementation(): IrSimpleFunction? =
    classDeclaration()?.takeUnless { it.modality == Modality.ABSTRACT }

internal fun IrSimpleFunction.usesBridge(implementation: IrSimpleFunction): Boolean =
    modality == Modality.ABSTRACT && !matchesDescriptor(implementation)

internal fun IrFunction.invocationTarget(): IrFunction {
    if (this !is IrSimpleFunction || !isFakeOverride) return this
    val target = resolveFakeOverrideOrSelf()
    if (!target.isFakeOverride) return target
    // An abstract fake override has no JVM method of its own. Even an abstract
    // class declaration takes precedence over an interface with the same descriptor.
    val logical = inheritedDeclaration() ?: return target
    return physicalDeclaration(logical)
}

// Full 2.5 first checks the winning declaration's annotation flag, then reads the
// physical method. Parameters have no such flag. The child owns generated bridges.
internal fun IrAnnotationContainer.annotationDeclaration(): IrAnnotationContainer {
    if (this is IrProperty) return reflectiveDeclaration()
    if (!lookupJvmMethodAnnotations) return this
    val method = annotationMethod()?.takeIf { it.isFakeOverride } ?: return this
    val logical = method.inheritedDeclaration() ?: return this
    if (this is IrSimpleFunction && !logical.hasBinaryAnnotations()) return logical
    val actual = method.physicalDeclaration(logical)
    return if (this is IrValueParameter) actual.parameters.getOrNull(indexInParameters) ?: this else actual
}

// A redeclaring interface can hide Any from the direct override edges. An explicit
// class declaration still wins, even when abstract or listed after the interface.
internal fun IrSimpleFunction.anyMethodDeclaration(): IrSimpleFunction? {
    if (!isMethodOfAny()) return null
    return classDeclaration() ?: allOverridden().firstOrNull { it.parentAsClass.classId == StandardClassIds.Any }
}

private fun IrSimpleFunction.physicalDeclaration(logical: IrSimpleFunction): IrSimpleFunction {
    val member = classDeclaration()
    if (member != null) {
        if (logical.matchesDescriptor(member)) return member
        if (member.modality != Modality.ABSTRACT) {
            // The bridge copies K2's selected getter. A var wins over an interface val
            // even when Full takes the property's annotations from that val.
            if (logical.correspondingPropertySymbol?.owner?.isVar == false &&
                member.correspondingPropertySymbol?.owner?.isVar == true) return member
            return logical
        }
    }
    val target = overriddenSymbols.firstNotNullOfOrNull {
        it.owner.resolveFakeOverrideMaybeAbstract()?.takeIf(logical::matchesDescriptor)
    } ?: logical
    // An interface still invokes its own declaration and checks the interface receiver.
    if (parentAsClass.isInterface || !target.parentAsClass.isInterface) return target
    return target.anyMethodDeclaration() ?: target
}

private fun IrSimpleFunction.matchesDescriptor(other: IrSimpleFunction): Boolean {
    if (this === other) return true
    val left = AnnotationSite(this)
    val right = AnnotationSite(other)
    return left.name == right.name && left.matches(right.descriptor() ?: return false)
}

private fun IrAnnotationContainer.annotationMethod(): IrSimpleFunction? = when (this) {
    is IrSimpleFunction -> this
    is IrValueParameter -> (parent as? IrSimpleFunction)?.takeUnless {
        // Full synthesizes an empty parameter when Kotlin did not serialize the setter slot.
        kind == IrParameterKind.Regular && it.correspondingPropertySymbol?.owner?.setter == it && indexName == null
    }
    else -> null
}

internal class AnnotationSite(private val function: IrSimpleFunction, val property: IrProperty? = null) {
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

    fun matches(descriptor: String): Boolean = descriptor == descriptor()

    fun descriptor(): String? {
        // @JvmName can put two distinct Kotlin declarations under the same name and JVM parameters.
        return buildString {
            append('(')
            for (p in parameters) append(p.slotType().unboxInlineClass().argumentDescriptor() ?: return null)
            if (function.isSuspend) append("Lkotlin/coroutines/Continuation;")
            append(')')
            append(when {
                property != null -> "V"
                function.isSuspend -> "Ljava/lang/Object;"
                accessor?.getter != function && function.returnType.isUnit() -> "V"
                else -> function.returnType.eraseTypeParameters().unboxInlineClass().argumentDescriptor() ?: return null
            })
        }
    }
}

// Both nullable and non-null reference arrays have a component descriptor on the JVM.
internal fun IrType.isReferenceArray(): Boolean = isArray() || isNullableArray()

internal fun IrType.argumentDescriptor(box: Boolean = false): String? {
    if (isReferenceArray()) {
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
    // Only the non-null function return handled above maps to void. Unit? is a JVM reference too.
    return if (id == StandardClassIds.Unit) "Lkotlin/Unit;" else ClassMapperLite.mapClass(id.asString())
}
