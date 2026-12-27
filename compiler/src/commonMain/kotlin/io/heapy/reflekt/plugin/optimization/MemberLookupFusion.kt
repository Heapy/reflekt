package io.heapy.reflekt.plugin.optimization

import io.heapy.reflekt.model.ClassOperation
import io.heapy.reflekt.plugin.recognition.*
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.ir.expressions.*
import org.jetbrains.kotlin.ir.types.classOrNull
import org.jetbrains.kotlin.ir.util.fqNameWhenAvailable

internal data class MemberLookup(
    val access: IrCall, val operation: ReflectionOperation, val receiver: IrExpression,
    val name: String? = null, val read: IrCall? = null,
) {
    val lite get() = operation.surface == Surface.LITE
}

/** Analyze the predicate without transforming either the collection or its receiver. */
internal class MemberLookupFusion(private val context: IrPluginContext, private val recognizer: ReflectionRecognizer) {
    private fun isSingle(call: IrCall): Boolean {
        val target = call.symbol.owner
        if (target.name.asString() != "single" || target.fqNameWhenAvailable?.asString() != "kotlin.collections.single" ||
            target.typeParameters.size != 1 || target.parameters.size !in 1..2) return false
        val owner = target.parameters.first().type.classOrNull?.owner?.fqNameWhenAvailable?.asString()
        if (owner != "kotlin.collections.Iterable" && owner != LIST) return false
        if (target.parameters.size == 2 && target.parameters.last().type.classOrNull != context.irBuiltIns.functionN(1).symbol)
            return false
        return true
    }

    fun analyze(call: IrCall): MemberLookup? {
        if (!isSingle(call)) return null
        val access = call.arguments[0] as? IrCall ?: return null
        val operation = recognizer.recognize(access) ?: return null
        val query = (operation.rule as? Rule.ClassQuery)?.operation ?: return null
        val receiver = access.arguments.singleOrNull() ?: return null
        val api = operation.surface.namespace + "."
        if (receiver.type.classOrNull?.owner?.fqNameWhenAvailable?.asString() != api + "KClass") return null
        if (query == ClassOperation.CONSTRUCTORS && call.arguments.size == 1 && operation.surface == Surface.KOTLIN)
            return MemberLookup(access, operation, receiver)
        if (query != ClassOperation.MEMBERS || call.arguments.size != 2) return null
        return named(call, access, operation, receiver)
    }

    // Fuse only the exact, side-effect-free predicate { it.name == "constant" }.
    private fun named(
        call: IrCall, access: IrCall, operation: ReflectionOperation, receiver: IrExpression,
    ): MemberLookup? {
        val lambda = (call.arguments[1] as? IrFunctionExpression)?.function ?: return null
        val result = (lambda.body as? IrBlockBody)?.statements?.singleOrNull() as? IrReturn ?: return null
        if (result.returnTargetSymbol != lambda.symbol) return null
        val comparison = result.value as? IrCall ?: return null
        if (comparison.symbol != context.irBuiltIns.eqeqSymbol) return null
        val constant = comparison.arguments.filterIsInstance<IrConst>().singleOrNull()?.value as? String ?: return null
        val read = comparison.arguments.filterIsInstance<IrCall>().singleOrNull() ?: return null
        val name = read.symbol.owner.correspondingPropertySymbol?.owner ?: return null
        if (name.fqNameWhenAvailable?.asString() != operation.surface.namespace + ".KCallable.name") return null
        val parameter = read.arguments.singleOrNull() as? IrGetValue ?: return null
        if (parameter.symbol != lambda.parameters.singleOrNull()?.symbol) return null
        return MemberLookup(access, operation, receiver, constant, read)
    }
}
