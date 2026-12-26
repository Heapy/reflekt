package io.heapy.reflekt.plugin.recognition

import org.jetbrains.kotlin.ir.declarations.IrParameterKind
import org.jetbrains.kotlin.ir.declarations.IrSimpleFunction
import org.jetbrains.kotlin.ir.expressions.IrCall
import org.jetbrains.kotlin.ir.symbols.IrSimpleFunctionSymbol
import org.jetbrains.kotlin.ir.types.IrType
import org.jetbrains.kotlin.ir.types.classOrNull
import org.jetbrains.kotlin.ir.util.fqNameWhenAvailable
import org.jetbrains.kotlin.load.kotlin.JvmPackagePartSource
import java.util.IdentityHashMap

/** Recognition depends on the declaration, never on a transformed argument or a source alias. */
internal class ReflectionRecognizer {
    private val cache = IdentityHashMap<IrSimpleFunctionSymbol, ReflectionOperation?>()

    fun recognize(call: IrCall): ReflectionOperation? = recognize(call.symbol)

    fun recognize(symbol: IrSimpleFunctionSymbol): ReflectionOperation? {
        if (cache.containsKey(symbol)) return cache[symbol]
        return recognize(symbol.owner).also { cache[symbol] = it }
    }

    private fun recognize(target: IrSimpleFunction): ReflectionOperation? {
        val fqName = target.fqNameWhenAvailable?.asString() ?: return null
        val surface = when {
            fqName.startsWith("kotlin.reflect.K") || fqName.startsWith("kotlin.reflect.full.") ||
                fqName.startsWith("kotlin.reflect.jvm.") -> Surface.KOTLIN
            fqName.startsWith("kotlinx.reflect.lite.") -> Surface.LITE
            fqName.startsWith("io.heapy.reflekt.Reflekt.") -> Surface.DSL
            fqName.startsWith("java.lang.reflect.") || fqName.startsWith("java.lang.Class.getDeclared") ||
                fqName == "java.lang.Class.forName" -> Surface.JAVA
            else -> return null
        }
        val signature = target.signature(fqName)
        OperationRegistry.match(signature)?.let { operation ->
            // Erased signatures cannot distinguish a more specific user extension such as
            // KFunction<String>.javaMethod. Verify the binary that owns the resolved symbol.
            return operation.takeIf { target.belongsTo(surface) }
        }
        if (surface == Surface.DSL) return null
        if (surface == Surface.KOTLIN || surface == Surface.LITE) {
            // KFunctionN and property accessors inherit call/callBy from KCallable. K2 can name
            // the derived symbol while retaining the base method's dispatch receiver.
            for (base in target.overriddenSymbols) {
                val inherited = recognize(base.owner)
                if (inherited != null && inherited.rule != Rule.Unsupported) return inherited
            }
            if (signature.name in setOf("equals", "hashCode", "toString", "invoke") &&
                signature.container.startsWith(surface.namespace + ".K")) return null
        }
        return ReflectionOperation(surface, signature, Rule.Unsupported)
    }

    private fun IrSimpleFunction.belongsTo(surface: Surface): Boolean {
        if (parameters.firstOrNull()?.kind != IrParameterKind.ExtensionReceiver) return true
        val owner = containerSource ?: correspondingPropertySymbol?.owner?.containerSource
        val module = (owner as? JvmPackagePartSource)?.moduleName ?: return false
        return when (surface) {
            Surface.KOTLIN -> module == "kotlin-reflection"
            Surface.LITE -> module == "kotlinx.reflect.lite"
            else -> false
        }
    }

    private fun IrSimpleFunction.signature(fqName: String): Signature {
        val property = correspondingPropertySymbol?.owner
        val form = when {
            property == null -> Form.FUNCTION
            property.setter?.symbol == symbol -> Form.SET
            else -> Form.GET
        }
        val first = parameters.firstOrNull()
        val receiver = when (first?.kind) {
            IrParameterKind.DispatchReceiver, IrParameterKind.ExtensionReceiver -> first.type.classifierName()
            else -> null
        }
        val arguments = parameters.drop(if (receiver != null) 1 else 0).map {
            val kind = if (it.kind == IrParameterKind.Regular) "" else "${it.kind}:"
            kind + it.type.classifierName() + if (it.varargElementType == null) "" else "..."
        }
        return Signature(fqName.substringBeforeLast('.'), receiver.orEmpty(), (property?.name ?: name).asString(),
            form, returnType.classifierName(), typeParameters.size, arguments, isSuspend)
    }

    private fun IrType.classifierName() = classOrNull?.owner?.fqNameWhenAvailable?.asString() ?: "*"
}
