package io.heapy.reflekt.plugin.symbols

import org.jetbrains.kotlin.backend.common.extensions.DeclarationFinder
import org.jetbrains.kotlin.descriptors.ClassKind
import org.jetbrains.kotlin.descriptors.DescriptorVisibilities
import org.jetbrains.kotlin.descriptors.Modality
import org.jetbrains.kotlin.ir.IrBuiltIns
import org.jetbrains.kotlin.ir.declarations.IrClass
import org.jetbrains.kotlin.ir.declarations.IrParameterKind
import org.jetbrains.kotlin.ir.declarations.IrSimpleFunction
import org.jetbrains.kotlin.ir.symbols.IrClassSymbol
import org.jetbrains.kotlin.ir.types.*
import org.jetbrains.kotlin.ir.util.functions
import org.jetbrains.kotlin.ir.util.properties
import org.jetbrains.kotlin.name.CallableId
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.name.Name

/** The generated SAM must also supply the array entry consumed by the ordinary binder. */
internal fun DeclarationFinder.slotInvoker(builtins: IrBuiltIns, suffix: String, arity: Int): IrClassSymbol {
    val name = "${suffix}Invoker"
    val id = ClassId.topLevel(FqName("io.heapy.reflekt.invocation.$name"))
    val type = findClass(id) ?: throw RuntimeMismatch("class $name")
    val owner = type.owner
    fun incompatible(): Nothing = throw RuntimeMismatch("interface $name", "Incompatible")
    // Record both member lookups for the source that emits the conversion.
    fun method(name: String) = findFunctions(CallableId(id, Name.identifier(name))).singleOrNull()?.owner
        ?: incompatible()
    if (owner.kind != ClassKind.INTERFACE || owner.visibility != DescriptorVisibilities.PUBLIC ||
        owner.typeParameters.isNotEmpty() || owner.properties.any { it.modality == Modality.ABSTRACT }) incompatible()
    val scalar = method("invoke$suffix")
    val array = method("invoke")
    if (owner.functions.singleOrNull { it.modality == Modality.ABSTRACT } != scalar ||
        !scalar.accepts(builtins, arity) { it.classOrNull == builtins.anyClass } ||
        !array.accepts(builtins, 1) { it.isSlotArray(builtins) }) incompatible()
    if (!owner.isArrayFunction(builtins)) incompatible()
    return type
}

private fun IrClass.isArrayFunction(builtins: IrBuiltIns): Boolean {
    val function = superTypes.singleOrNull { it.classOrNull == builtins.functionN(1).symbol } as? IrSimpleType
        ?: return false
    return function.arguments.size == 2 && function.arguments.first().typeOrNull.isSlotArray(builtins) &&
        function.arguments.last().typeOrNull?.classOrNull == builtins.anyClass
}

private fun IrSimpleFunction.accepts(builtins: IrBuiltIns, count: Int, input: (IrType) -> Boolean): Boolean =
    isRuntimeVisible() && !isSuspend && typeParameters.isEmpty() && returnType.classOrNull == builtins.anyClass &&
        parameters.size == count + 1 && parameters.first().kind == IrParameterKind.DispatchReceiver &&
        parameters.drop(1).all { it.kind == IrParameterKind.Regular && it.varargElementType == null && input(it.type) }

private fun IrType?.isSlotArray(builtins: IrBuiltIns): Boolean =
    this is IrSimpleType && classOrNull == builtins.arrayClass &&
        arguments.singleOrNull()?.typeOrNull?.classOrNull == builtins.anyClass
