package org.jetbrains.reflekt.plugin

import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.backend.common.lower.DeclarationIrBuilder
import org.jetbrains.kotlin.ir.builders.*
import org.jetbrains.kotlin.ir.expressions.*
import org.jetbrains.kotlin.ir.symbols.IrSymbol
import org.jetbrains.kotlin.ir.types.*
import org.jetbrains.kotlin.ir.util.*
import org.jetbrains.kotlin.name.CallableId
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.name.Name

internal class DynamicLowering(private val plugin: IrPluginContext) {
    private val operations = Members.operations + setOf(
        "isData", "isInner", "isValue", "isCompanion", "isOpen", "isFinal", "isSealed", "isAbstract", "isFun",
        "visibility", "objectInstance", "createInstance",
    )
    private val common = setOf("parameters", "annotations", "returnType", "typeParameters", "visibility",
        "isFinal", "isOpen", "isAbstract", "isSuspend", "call", "callBy", "container")
    private val flags = setOf("isInline", "isOperator", "isInfix", "isExternal")

    private fun helper(name: String) = plugin.finderForBuiltins()
        .findFunctions(CallableId(FqName("org.jetbrains.reflekt"), Name.identifier(name))).single()

    fun lower(call: IrCall, scope: IrSymbol): IrExpression {
        val target = call.symbol.owner
        val fqName = target.fqNameWhenAvailable?.asString() ?: return call
        if (!fqName.startsWith("kotlin.reflect.")) return call
        val receiver = call.arguments.firstOrNull() ?: return call
        val op = target.correspondingPropertySymbol?.owner?.name?.asString() ?: target.name.asString()
        val builtins = plugin.irBuiltIns
        val builder = DeclarationIrBuilder(plugin, scope, call.startOffset, call.endOffset)
        with(builder) {
            if (receiver.type.classOrNull == builtins.kClassClass && op in operations &&
                (fqName.startsWith("kotlin.reflect.KClass.") || fqName.startsWith("kotlin.reflect.full."))) {
                val value = irCall(helper("indexedClassValue")).apply {
                    arguments[0] = receiver
                    arguments[1] = irString(op)
                }
                return irAs(value, call.type)
            }
            if (fqName.startsWith("kotlin.reflect.full.") && op in setOf(
                    "instanceParameter", "extensionReceiverParameter", "valueParameters", "findParameterByName",
                )) {
                return irCall(helper("indexed" + op.replaceFirstChar(Char::uppercase)), call.type).apply {
                    call.arguments.forEachIndexed { index, arg -> arguments[index] = arg }
                }
            }
            if (op == "setter" && fqName.startsWith("kotlin.reflect.KMutableProperty1.")) {
                return irCall(helper("indexedSetter"), call.type).apply {
                    for ((i, arg) in (receiver.type as IrSimpleType).arguments.withIndex()) {
                        typeArguments[i] = arg.typeOrNull ?: builtins.anyNType
                    }
                    arguments[0] = receiver
                }
            }
            val owner = target.parentClassOrNull?.name?.asString() ?: return call
            if (owner !in setOf("KCallable", "KFunction", "KProperty", "KProperty1", "KProperty2",
                    "KMutableProperty", "KMutableProperty1", "KMutableProperty2") && !owner.startsWith("KFunction")) return call
            if (op !in common && op !in flags) return call
            val lookup = helper(if (op in flags) "indexedFunction" else "indexedCallable")
            val base = lookup.owner.returnType.classOrNull ?: return call
            val method = base.owner.functions.singleOrNull { it.name == target.name }
                ?: base.owner.properties.singleOrNull { it.name.asString() == op }?.getter ?: return call
            val resolved = irCall(lookup, base.starProjectedType).apply {
                typeArguments[0] = builtins.anyNType
                arguments[0] = receiver
            }
            return irCall(method.symbol, call.type).apply {
                arguments[0] = resolved
                for (i in 1 until call.arguments.size) arguments[i] = call.arguments[i]
            }
        }
    }
}
