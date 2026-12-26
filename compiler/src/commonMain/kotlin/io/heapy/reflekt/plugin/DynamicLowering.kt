package io.heapy.reflekt.plugin

import io.heapy.reflekt.ClassModifiers
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.backend.common.lower.DeclarationIrBuilder
import org.jetbrains.kotlin.ir.builders.*
import org.jetbrains.kotlin.ir.expressions.*
import org.jetbrains.kotlin.ir.symbols.IrSimpleFunctionSymbol
import org.jetbrains.kotlin.ir.symbols.IrSymbol
import org.jetbrains.kotlin.ir.types.*
import org.jetbrains.kotlin.ir.util.*
import org.jetbrains.kotlin.name.CallableId
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.name.Name

internal class DynamicLowering(private val plugin: IrPluginContext) {
    private val modifiers = mapOf(
        "isData" to ClassModifiers.DATA, "isInner" to ClassModifiers.INNER, "isValue" to ClassModifiers.VALUE,
        "isCompanion" to ClassModifiers.COMPANION, "isOpen" to ClassModifiers.OPEN, "isFinal" to ClassModifiers.FINAL,
        "isSealed" to ClassModifiers.SEALED, "isAbstract" to ClassModifiers.ABSTRACT, "isFun" to ClassModifiers.FUN,
    )
    private val operations = Members.operations + modifiers.keys +
        setOf("visibility", "objectInstance", "createInstance", "staticFunctions", "staticProperties")
    private val common = setOf("parameters", "annotations", "returnType", "typeParameters", "visibility",
        "isFinal", "isOpen", "isAbstract", "isSuspend", "call", "callBy", "container")
    private val flags = setOf("isInline", "isOperator", "isInfix", "isExternal")

    private val helpers = mutableMapOf<String, IrSimpleFunctionSymbol>()

    private fun helper(name: String) = helpers.getOrPut(name) {
        plugin.finderForBuiltins().findFunctions(CallableId(FqName("io.heapy.reflekt"), Name.identifier(name))).single()
    }

    private fun IrBuilderWithScope.invocationTarget(receiver: IrExpression): IrCall? {
        if (receiver !is IrCall) return null
        val target = when (receiver.symbol) {
            helper("indexedSingleMember") -> helper("indexedMemberTarget")
            helper("indexedSingleConstructor") -> helper("indexedConstructorTarget")
            else -> return null
        }
        return irCall(target).apply {
            receiver.arguments.forEachIndexed { index, arg -> arguments[index] = arg }
        }
    }

    fun singleMember(call: IrCall, type: IrExpression, name: String?, lite: Boolean, scope: IrSymbol): IrExpression {
        val builder = DeclarationIrBuilder(plugin, scope, call.startOffset, call.endOffset)
        val function = when {
            name == null -> "indexedSingleConstructor"
            lite -> "liteSingleMember"
            else -> "indexedSingleMember"
        }
        return builder.irCall(helper(function), call.type).apply {
            arguments[0] = type
            if (name != null) arguments[1] = builder.irString(name)
        }
    }

    fun lower(call: IrCall, scope: IrSymbol): IrExpression {
        val target = call.symbol.owner
        val fqName = target.fqNameWhenAvailable?.asString() ?: return call
        if (!fqName.startsWith("kotlin.reflect.") && !fqName.startsWith("kotlinx.reflect.lite.")) return call
        val receiver = call.arguments.firstOrNull() ?: return call
        val op = target.correspondingPropertySymbol?.owner?.name?.asString() ?: target.name.asString()
        val builtins = plugin.irBuiltIns
        val builder = DeclarationIrBuilder(plugin, scope, call.startOffset, call.endOffset)
        with(builder) {
            if (fqName.startsWith("kotlinx.reflect.lite.")) {
                val name = when (op) {
                    "callSuspend" -> "liteCallSuspend"
                    "kotlin" -> "liteClass"
                    "kotlinPackage" -> "litePackage"
                    "kotlinProperty" -> "litePropertyFromField"
                    "kotlinFunction" -> if (target.typeParameters.isEmpty()) "liteFunctionFromMethod" else "liteFunctionFromConstructor"
                    "java" -> "liteJava"
                    "javaConstructor", "javaMethod", "javaGetter", "javaSetter", "javaField", "javaType" ->
                        "lite" + op.replaceFirstChar(Char::uppercase)
                    "primaryConstructor" -> "litePrimary"
                    "companionObject" -> "liteCompanion"
                    "isAccessible" -> if (call.arguments.size == 1) "liteAccessible" else "setLiteAccessible"
                    else -> return call
                }
                return irCall(helper(name), call.type).apply {
                    call.typeArguments.forEachIndexed { index, arg -> typeArguments[index] = arg }
                    call.arguments.forEachIndexed { index, arg -> arguments[index] = arg }
                }
            }
            if (op == "isAccessible" && fqName.startsWith("kotlin.reflect.jvm.")) {
                return irCall(helper(if (call.arguments.size == 1) "indexedAccessible" else "setIndexedAccessible")).apply {
                    call.arguments.forEachIndexed { index, arg -> arguments[index] = arg }
                }
            }
            if (receiver.type.classOrNull == builtins.kClassClass && op in operations &&
                (fqName.startsWith("kotlin.reflect.KClass.") || fqName.startsWith("kotlin.reflect.full."))) {
                modifiers[op]?.let { flag ->
                    return irCall(helper("indexedClassFlag")).apply {
                        arguments[0] = receiver
                        arguments[1] = irInt(flag)
                    }
                }
                val value = irCall(helper("indexedClassValue")).apply {
                    arguments[0] = receiver
                    arguments[1] = irString(op)
                }
                return irAs(value, call.type)
            }
            if (fqName.startsWith("kotlin.reflect.full.") && op in setOf(
                    "isSubtypeOf", "isSupertypeOf", "createType", "instanceParameter", "extensionReceiverParameter", "valueParameters", "findParameterByName",
                )) {
                return irCall(helper("indexed" + op.replaceFirstChar(Char::uppercase)), call.type).apply {
                    call.arguments.forEachIndexed { index, arg -> arguments[index] = arg }
                }
            }
            if (fqName.startsWith("kotlin.reflect.full.")) {
                if (op == "callSuspend" || op == "callSuspendBy") {
                    return irCall(helper("indexed" + op.replaceFirstChar(Char::uppercase)), call.type).apply {
                        typeArguments[0] = call.type
                        call.arguments.forEachIndexed { index, arg -> arguments[index] = arg }
                    }
                }
                if (op == "findAnnotations" && call.typeArguments.size == 1) {
                    return irCall(helper(if (call.arguments.size == 1) "indexedFindAnnotations" else "indexedAnnotationsOf"), call.type).apply {
                        typeArguments[0] = call.typeArguments[0]
                        call.arguments.forEachIndexed { index, arg -> arguments[index] = arg }
                    }
                }
                if (op == "findAnnotation" || op == "hasAnnotation") {
                    return irCall(helper("indexed" + op.replaceFirstChar(Char::uppercase)), call.type).apply {
                        typeArguments[0] = call.typeArguments[0]
                        arguments[0] = receiver
                    }
                }
                if (op in setOf("cast", "safeCast", "isSubclassOf", "isSuperclassOf")) {
                    val name = if (op == "cast") "checkedCast" else "indexed" + op.replaceFirstChar(Char::uppercase)
                    val value = irCall(helper(name)).apply {
                        if (op == "cast") {
                            typeArguments[0] = builtins.anyType
                            type = builtins.anyType
                        }
                        arguments[0] = receiver
                        arguments[1] = call.arguments[1]
                    }
                    return irAs(value, call.type)
                }
            }
            if (op == "isLateinit" || op == "isConst") {
                return irCall(helper("indexed" + op.replaceFirstChar(Char::uppercase))).apply { arguments[0] = receiver }
            }
            val owner = target.parentClassOrNull?.name?.asString() ?: return call
            val property = owner.removePrefix("KMutable").removePrefix("K")
            if (op in setOf("getter", "setter") && property in setOf("Property0", "Property1", "Property2")) {
                return irCall(helper("indexed" + op.replaceFirstChar(Char::uppercase) + owner.last()), call.type).apply {
                    for ((i, arg) in (receiver.type as IrSimpleType).arguments.withIndex()) {
                        typeArguments[i] = arg.typeOrNull ?: builtins.anyNType
                    }
                    arguments[0] = receiver
                }
            }
            if (owner != "KCallable" && !owner.startsWith("KFunction") &&
                !owner.startsWith("KSuspendFunction") && !property.startsWith("Property")) return call
            if (op !in common && op !in flags) return call
            val lookup = helper(if (op in flags) "indexedFunction" else "indexedCallable")
            val base = lookup.owner.returnType.classOrNull ?: return call
            val method = base.owner.functions.singleOrNull { it.name == target.name }
                ?: base.owner.properties.singleOrNull { it.name.asString() == op }?.getter ?: return call
            val immediate = if (op == "call" || op == "callBy") invocationTarget(receiver) else null
            val resolved = immediate ?: irCall(lookup, base.starProjectedType).apply {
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
