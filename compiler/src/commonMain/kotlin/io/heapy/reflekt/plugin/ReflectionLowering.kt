package io.heapy.reflekt.plugin

import io.heapy.reflekt.ClassOperation
import io.heapy.reflekt.plugin.generation.MemberGenerator
import io.heapy.reflekt.plugin.generation.callable
import io.heapy.reflekt.plugin.recognition.*
import io.heapy.reflekt.plugin.resolution.*
import io.heapy.reflekt.plugin.diagnostics.CoverageReport
import org.jetbrains.kotlin.backend.common.IrElementTransformerVoidWithContext
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.backend.common.lower.DeclarationIrBuilder
import org.jetbrains.kotlin.cli.common.messages.CompilerMessageLocation
import org.jetbrains.kotlin.cli.common.messages.CompilerMessageSeverity
import org.jetbrains.kotlin.config.CompilerConfiguration
import org.jetbrains.kotlin.config.messageCollector
import org.jetbrains.kotlin.config.lookupTracker
import org.jetbrains.kotlin.incremental.components.Position
import org.jetbrains.kotlin.incremental.components.ScopeKind
import org.jetbrains.kotlin.resolve.sam.SAM_LOOKUP_NAME
import org.jetbrains.kotlin.descriptors.*
import org.jetbrains.kotlin.ir.builders.*
import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.expressions.*
import org.jetbrains.kotlin.ir.symbols.IrClassSymbol
import org.jetbrains.kotlin.ir.expressions.impl.IrClassReferenceImpl
import org.jetbrains.kotlin.ir.expressions.impl.IrGetEnumValueImpl
import org.jetbrains.kotlin.ir.types.*
import org.jetbrains.kotlin.ir.util.*
import org.jetbrains.kotlin.ir.util.isSubtypeOfClass

/** Fold literals first. Route remaining supported operations through the per-class index. */
internal class ReflectionLowering(
    private val context: IrPluginContext,
    private val configuration: CompilerConfiguration,
    symbols: CompilerSymbols,
) : IrElementTransformerVoidWithContext() {
    private val recognizer = ReflectionRecognizer()
    private val members = MemberGenerator(context, symbols)
    private val rewriteStandard = configuration.get(rewriteReflection, true)

    private val dynamic = DynamicLowering(context, symbols)
    private val resolver = ReflectionResolver(rewriteStandard)
    val coverage = CoverageReport(configuration)

    override fun visitCall(expression: IrCall): IrExpression {
        if (rewriteStandard && expression.symbol.owner.name.asString() == "single") {
            singleMember(expression)?.let { return it }
        }
        val operation = recognizer.recognize(expression) ?: return super.visitCall(expression)
        val classReceiver = expression.arguments.firstOrNull()?.type?.classOrNull == context.irBuiltIns.kClassClass
        val decision = resolver.resolve(operation, classReceiver)
        if (rewriteStandard && operation.surface == Surface.LITE) {
            liteLiteral(expression)?.let { literal ->
                fold(expression, operation, literal)?.let { return recordDirect(expression, operation, it) }
            }
        }
        super.visitCall(expression)
        val scope = currentScope?.scope?.scopeOwnerSymbol ?: return expression
        if (operation.surface == Surface.DSL || rewriteStandard && operation.surface == Surface.KOTLIN) {
            fold(expression, operation)?.let { return recordDirect(expression, operation, it) }
        }
        coverage.record(currentFile, expression, decision)
        return dynamic.lower(expression, scope, decision)
    }

    private fun recordDirect(call: IrCall, operation: ReflectionOperation, result: IrExpression): IrExpression {
        val path = if (result is IrConst || result is IrGetEnumValue) Resolution.Constant else Resolution.Direct
        coverage.record(currentFile, call, ResolvedCall(operation, path))
        return result
    }

    // Only collapse the exact T::class.java.kotlin chain. A computed Class must still be evaluated.
    private fun liteLiteral(call: IrCall): IrClassReference? {
        val lite = call.arguments.firstOrNull() as? IrCall ?: return null
        val java = lite.arguments.singleOrNull() as? IrCall ?: return null
        val literal = java.arguments.singleOrNull() as? IrClassReference ?: return null
        val getter = call.symbol.owner
        if (getter.parentClassOrNull?.fqNameWhenAvailable?.asString() != "kotlinx.reflect.lite.KClass") return null
        if (lite.symbol.owner.correspondingPropertySymbol?.owner?.fqNameWhenAvailable?.asString() !=
            "kotlinx.reflect.lite.jvm.kotlin") return null
        if (java.symbol.owner.correspondingPropertySymbol?.owner?.fqNameWhenAvailable?.asString() !=
            "kotlin.jvm.java") return null
        return literal
    }

    private fun singleMember(call: IrCall): IrExpression? {
        if (call.symbol.owner.fqNameWhenAvailable?.asString() != "kotlin.collections.single" ||
            call.arguments.size !in 1..2) return null
        val access = call.arguments[0] as? IrCall ?: return null
        val operation = recognizer.recognize(access) ?: return null
        val query = (operation.rule as? Rule.ClassQuery)?.operation ?: return null
        val type = access.arguments.singleOrNull() ?: return null
        val lite = when (type.type.classOrNull?.owner?.fqNameWhenAvailable?.asString()) {
            "kotlin.reflect.KClass" -> false
            "kotlinx.reflect.lite.KClass" -> true
            else -> return null
        }
        val api = if (lite) "kotlinx.reflect.lite." else "kotlin.reflect."
        if (operation.surface.namespace + "." != api) return null
        val constant = when {
            query == ClassOperation.CONSTRUCTORS && call.arguments.size == 1 && !lite -> null
            query == ClassOperation.MEMBERS && call.arguments.size == 2 -> memberName(call, api) ?: return null
            else -> return null
        }
        val scope = currentScope?.scope?.scopeOwnerSymbol ?: return null
        if (type is IrClassReference && !lite) {
            val direct = fold(access, operation, singleName = constant ?: "<init>") ?: return null
            return recordDirect(access, operation, direct)
        }
        val rewritten = dynamic.singleMember(call, type.transform(this, null), constant, lite, scope)
        coverage.record(currentFile, access, resolver.resolve(operation, classReceiver = true))
        return rewritten
    }

    // Fuse only the exact, side-effect-free predicate { it.name == "constant" }.
    private fun memberName(call: IrCall, api: String): String? {
        val lambda = (call.arguments[1] as? IrFunctionExpression)?.function ?: return null
        val result = (lambda.body as? IrBlockBody)?.statements?.singleOrNull() as? IrReturn ?: return null
        if (result.returnTargetSymbol != lambda.symbol) return null
        val comparison = result.value as? IrCall ?: return null
        if (comparison.symbol != context.irBuiltIns.eqeqSymbol) return null
        val constant = comparison.arguments.filterIsInstance<IrConst>().singleOrNull()?.value as? String ?: return null
        val read = comparison.arguments.filterIsInstance<IrCall>().singleOrNull() ?: return null
        val name = read.symbol.owner.correspondingPropertySymbol?.owner ?: return null
        if (name.fqNameWhenAvailable?.asString() != "${api}KCallable.name") return null
        val parameter = read.arguments.singleOrNull() as? IrGetValue ?: return null
        if (parameter.symbol != lambda.parameters.singleOrNull()?.symbol) return null
        return constant
    }

    private fun fold(
        expression: IrCall, recognized: ReflectionOperation, lite: IrClassReference? = null, singleName: String? = null,
    ): IrExpression? {
        val receiver = lite ?: expression.arguments.firstOrNull()
        val dsl = recognized.surface == Surface.DSL && receiver is IrGetObjectValue
        if (!dsl && receiver !is IrClassReference) return null
        val symbol = if (dsl) expression.typeArguments.firstOrNull()?.classOrNull
            else (receiver as IrClassReference).symbol as? IrClassSymbol
        val type = symbol?.owner ?: return null
        if (type.fqNameWhenAvailable == null || type.isLocal ||
            type.fqNameWhenAvailable!!.asString().startsWith("kotlin.")) return null
        val rule = recognized.rule
        val operation = (rule as? Rule.ClassQuery)?.operation
        val action = (rule as? Rule.Helper)?.literal
        if (type.isFromJava() && action == null && operation != ClassOperation.CREATE_INSTANCE &&
            rule != Rule.Intrinsic.CLASS_OF && rule != Rule.Intrinsic.IS_INSTANCE) return null
        val scope = currentScope?.scope?.scopeOwnerSymbol ?: return null
        val builder = DeclarationIrBuilder(context, scope, expression.startOffset, expression.endOffset)
        val result = with(builder) {
            when {
                rule == Rule.Intrinsic.CLASS_OF ->
                    IrClassReferenceImpl(startOffset, endOffset, expression.type, symbol, type.symbol.starProjectedType)
                operation == ClassOperation.CREATE_INSTANCE -> instantiate(type, expression, strict = dsl)
                rule == Rule.Intrinsic.CONSTRUCTOR && type.typeParameters.isEmpty() -> factory(type, expression)
                rule == Rule.Intrinsic.IS_INSTANCE -> irIs(expression.arguments[1]!!, symbol.starProjectedType)
                rule == Rule.Intrinsic.SIMPLE_NAME -> irString(type.name.asString())
                rule == Rule.Intrinsic.QUALIFIED_NAME -> irString(type.fqNameWhenAvailable!!.asString())
                action == LiteralOperation.CAST -> members.cast(this, type, expression)
                action == LiteralOperation.SAFE_CAST -> typeOperator(
                    expression.type, expression.arguments[1]!!, IrTypeOperator.SAFE_CAST, symbol.starProjectedType
                )
                action == LiteralOperation.SUBCLASS || action == LiteralOperation.SUPERCLASS -> {
                    val other = (expression.arguments[1] as? IrClassReference)?.symbol as? IrClassSymbol ?: return null
                    this@ReflectionLowering.context.recordLookup(other.owner, currentFile)
                    irBoolean(if (action == LiteralOperation.SUBCLASS) symbol.isSubtypeOfClass(other) else other.isSubtypeOfClass(symbol))
                }
                operation?.emittedByMembers == true && lite == null -> {
                    val parent = currentDeclarationParent ?: return null
                    members.lower(this, parent, type, expression, operation, singleName = singleName)
                }
                operation == ClassOperation.VISIBILITY -> {
                    val visibility = type.visibility.name.uppercase()
                    val entry = expression.type.classOrNull?.owner?.declarations
                        ?.filterIsInstance<IrEnumEntry>()?.singleOrNull { it.name.asString() == visibility }
                        ?: return null
                    IrGetEnumValueImpl(startOffset, endOffset, expression.type.makeNotNull(), entry.symbol)
                }
                operation == ClassOperation.IS_DATA -> irBoolean(type.isData)
                operation == ClassOperation.IS_COMPANION -> irBoolean(type.isCompanion)
                operation == ClassOperation.IS_FUN -> irBoolean(type.isFun)
                operation == ClassOperation.IS_INNER -> irBoolean(type.isInner)
                operation == ClassOperation.IS_VALUE -> irBoolean(type.isValue)
                operation == ClassOperation.IS_FINAL -> irBoolean(type.modality == Modality.FINAL)
                operation == ClassOperation.IS_OPEN -> irBoolean(type.modality == Modality.OPEN)
                operation == ClassOperation.IS_SEALED -> irBoolean(type.modality == Modality.SEALED)
                operation == ClassOperation.IS_ABSTRACT -> irBoolean(type.modality == Modality.ABSTRACT)
                operation == ClassOperation.OBJECT_INSTANCE -> if (type.kind == ClassKind.OBJECT)
                    irGetObjectValue(type.defaultType, symbol) else irNull(expression.type)
                else -> null
            }
        } ?: return null
        context.recordLookup(type, currentFile)
        // Kotlin IC invalidates this lookup for any member-set change, including newly added names.
        // Recording only the members that exist today misses additions in a different source file.
        if (operation?.emittedByMembers == true || operation == ClassOperation.CREATE_INSTANCE || rule == Rule.Intrinsic.CONSTRUCTOR) {
            configuration.lookupTracker?.record(
                currentFile.fileEntry.name, Position.NO_POSITION, type.fqNameWhenAvailable!!.asString(),
                ScopeKind.CLASSIFIER, SAM_LOOKUP_NAME.asString(),
            )
        }
        return result
    }

    @OptIn(org.jetbrains.kotlin.config.MessageCollectorAccess::class)
    private fun IrBuilderWithScope.instantiate(type: IrClass, call: IrCall, strict: Boolean): IrExpression? {
        if (type.typeParameters.isNotEmpty()) return null
        val constructor = type.constructors.singleOrNull { candidate ->
            candidate.parameters.all { it.defaultValue != null }
        }
        if (constructor == null || constructor.visibility != DescriptorVisibilities.PUBLIC ||
            type.kind != ClassKind.CLASS || type.modality in setOf(Modality.ABSTRACT, Modality.SEALED) || type.isInner) {
            if (strict) {
                val file = currentFile.fileEntry
                configuration.messageCollector.report(
                    CompilerMessageSeverity.ERROR,
                    "Reflekt requires one public constructor with no required parameters for ${type.name}",
                    CompilerMessageLocation.create(file.name, file.getLineNumber(call.startOffset) + 1,
                        file.getColumnNumber(call.startOffset) + 1, null),
                )
            }
            return null
        }
        return irCallConstructor(constructor.symbol, emptyList())
    }

    private fun IrBuilderWithScope.factory(type: IrClass, call: IrCall): IrExpression? {
        val signature = call.type as? IrSimpleType ?: return null
        val parameters = signature.arguments.dropLast(1).map { it.typeOrNull ?: return null }
        if (signature.classOrNull != context.irBuiltIns.functionN(parameters.size).symbol) return null
        val target = type.constructors.singleOrNull {
            it.visibility == DescriptorVisibilities.PUBLIC && it.parameters.map { p -> p.type } == parameters
        } ?: return null
        return callable(this@ReflectionLowering.context, currentDeclarationParent ?: return null, target)
    }
}
