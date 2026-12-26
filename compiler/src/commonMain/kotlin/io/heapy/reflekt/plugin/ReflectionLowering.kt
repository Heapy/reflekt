package io.heapy.reflekt.plugin

import io.heapy.reflekt.ClassOperation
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

private const val DSL = "io.heapy.reflekt.Reflekt"

/** Fold literals first. Route remaining supported operations through the per-class index. */
internal class ReflectionLowering(
    private val context: IrPluginContext,
    private val configuration: CompilerConfiguration,
    symbols: CompilerSymbols,
) : IrElementTransformerVoidWithContext() {
    private val members = Members(context)
    private val rewriteStandard = configuration.get(rewriteReflection, true)

    private val dynamic = DynamicLowering(context, symbols)
    val coverage = Coverage(configuration)

    override fun visitCall(expression: IrCall): IrExpression {
        if (rewriteStandard && expression.symbol.owner.name.asString() == "single") {
            singleMember(expression)?.let { return it }
        }
        if (rewriteStandard) liteLiteral(expression)?.let { literal ->
            val direct = fold(expression, literal)
            if (direct !== expression) {
                coverage.record(currentFile, expression, direct, direct)
                return direct
            }
        }
        super.visitCall(expression)
        val folded = fold(expression)
        val result = if (folded !== expression || !rewriteStandard || currentScope == null) folded
            else dynamic.lower(expression, currentScope!!.scope.scopeOwnerSymbol)
        coverage.record(currentFile, expression, folded, result)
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
        val property = access.symbol.owner.correspondingPropertySymbol?.owner ?: return null
        val type = access.arguments.singleOrNull() ?: return null
        val lite = when (type.type.classOrNull?.owner?.fqNameWhenAvailable?.asString()) {
            "kotlin.reflect.KClass" -> false
            "kotlinx.reflect.lite.KClass" -> true
            else -> return null
        }
        val api = if (lite) "kotlinx.reflect.lite." else "kotlin.reflect."
        if (property.fqNameWhenAvailable?.asString()?.startsWith(api) != true) return null
        val constant = when {
            property.name.asString() == "constructors" && call.arguments.size == 1 && !lite -> null
            property.name.asString() == "members" && call.arguments.size == 2 -> memberName(call, api) ?: return null
            else -> return null
        }
        val scope = currentScope?.scope?.scopeOwnerSymbol ?: return null
        if (type is IrClassReference && !lite) {
            val direct = fold(access, singleName = constant ?: "<init>")
            if (direct === access) return null
            coverage.record(currentFile, access, direct, direct)
            return direct
        }
        val rewritten = dynamic.singleMember(call, type.transform(this, null), constant, lite, scope)
        coverage.record(currentFile, access, access, rewritten)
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

    private fun fold(expression: IrCall, lite: IrClassReference? = null, singleName: String? = null): IrExpression {
        val receiver = lite ?: expression.arguments.firstOrNull()
        if (receiver !is IrClassReference && receiver !is IrGetObjectValue) return expression
        val callee = expression.symbol.owner
        val name = callee.fqNameWhenAvailable?.asString() ?: return expression
        val literal = receiver as? IrClassReference
        val dsl = name.startsWith("$DSL.") && expression.arguments.firstOrNull() is IrGetObjectValue
        if (!dsl && (literal == null || !rewriteStandard)) return expression
        val symbol = if (dsl) expression.typeArguments.firstOrNull()?.classOrNull
            else literal?.symbol as? IrClassSymbol
        val type = symbol?.owner ?: return expression
        if (type.fqNameWhenAvailable == null || type.isLocal ||
            type.fqNameWhenAvailable!!.asString().startsWith("kotlin.")) return expression
        // Java member lists, platform signatures and modality still require the platform implementation.
        if (type.isFromJava() && name !in setOf("$DSL.classOf", "$DSL.createInstance",
                "kotlin.reflect.full.createInstance", "kotlin.reflect.KClass.isInstance", "kotlin.reflect.full.cast",
                "kotlin.reflect.full.safeCast", "kotlin.reflect.full.isSubclassOf", "kotlin.reflect.full.isSuperclassOf")) return expression
        val builder = DeclarationIrBuilder(context, currentScope!!.scope.scopeOwnerSymbol, expression.startOffset, expression.endOffset)
        val property = callee.correspondingPropertySymbol?.owner
        val operation = when {
            name == "$DSL.constructors" -> ClassOperation.CONSTRUCTORS
            name == "$DSL.properties" -> ClassOperation.MEMBER_PROPERTIES
            name == "$DSL.methods" -> ClassOperation.MEMBER_FUNCTIONS
            name.startsWith("kotlin.reflect.full.") || name.startsWith("kotlin.reflect.KClass.") ->
                property?.name?.asString()?.let(ClassOperation.byName::get)
            else -> null
        }
        val result = with(builder) {
            when {
                name == "$DSL.classOf" -> IrClassReferenceImpl(startOffset, endOffset, expression.type, symbol, type.symbol.starProjectedType)
                name == "$DSL.createInstance" && expression.arguments.size == 1 ->
                    instantiate(type, expression, strict = true)
                name == "kotlin.reflect.full.createInstance" && literal != null ->
                    instantiate(type, expression, strict = false)
                name == "$DSL.constructor" && type.typeParameters.isEmpty() ->
                    factory(type, expression)
                name == "kotlin.reflect.KClass.isInstance" -> irIs(expression.arguments[1]!!, symbol.starProjectedType)
                name == "kotlin.reflect.full.cast" -> members.cast(this, type, expression)
                name == "kotlin.reflect.full.safeCast" -> typeOperator(
                    expression.type, expression.arguments[1]!!, IrTypeOperator.SAFE_CAST, symbol.starProjectedType
                )
                name == "kotlin.reflect.full.isSubclassOf" || name == "kotlin.reflect.full.isSuperclassOf" -> {
                    val other = (expression.arguments[1] as? IrClassReference)?.symbol as? IrClassSymbol ?: return expression
                    this@ReflectionLowering.context.recordLookup(other.owner, currentFile)
                    irBoolean(if (name.endsWith("isSubclassOf")) symbol.isSubtypeOfClass(other) else other.isSubtypeOfClass(symbol))
                }
                operation?.emittedByMembers == true -> {
                    val parent = currentDeclarationParent ?: return expression
                    members.lower(this, parent, type, expression, operation, singleName = singleName)
                }
                literal != null && (lite != null || callee.parentClassOrNull?.fqNameWhenAvailable?.asString() == "kotlin.reflect.KClass") ->
                    when (callee.correspondingPropertySymbol?.owner?.name?.asString()) {
                        "visibility" -> {
                            val visibility = type.visibility.name.uppercase()
                            val entry = expression.type.classOrNull?.owner?.declarations
                                ?.filterIsInstance<IrEnumEntry>()?.singleOrNull { it.name.asString() == visibility }
                                ?: return expression
                            IrGetEnumValueImpl(startOffset, endOffset, expression.type.makeNotNull(), entry.symbol)
                        }
                        "simpleName" -> irString(type.name.asString())
                        "qualifiedName" -> irString(type.fqNameWhenAvailable!!.asString())
                        "isData" -> irBoolean(type.isData)
                        "isCompanion" -> irBoolean(type.isCompanion)
                        "isFun" -> irBoolean(type.isFun)
                        "isInner" -> irBoolean(type.isInner)
                        "isValue" -> irBoolean(type.isValue)
                        "isFinal" -> irBoolean(type.modality == Modality.FINAL)
                        "isOpen" -> irBoolean(type.modality == Modality.OPEN)
                        "isSealed" -> irBoolean(type.modality == Modality.SEALED)
                        "isAbstract" -> irBoolean(type.modality == Modality.ABSTRACT)
                        "objectInstance" -> if (type.kind == ClassKind.OBJECT) irGetObjectValue(type.defaultType, symbol)
                            else irNull(expression.type)
                        else -> null
                    }
                else -> null
            }
        } ?: return expression
        context.recordLookup(type, currentFile)
        // Kotlin IC invalidates this lookup for any member-set change, including newly added names.
        // Recording only the members that exist today misses additions in a different source file.
        if (operation?.emittedByMembers == true || name.endsWith(".createInstance") || name == "$DSL.constructor") {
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
