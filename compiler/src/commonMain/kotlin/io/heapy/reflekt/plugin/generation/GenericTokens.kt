package io.heapy.reflekt.plugin.generation

import io.heapy.reflekt.plugin.analysis.extensionMarker
import io.heapy.reflekt.plugin.analysis.hasFlexibleArrayElements
import io.heapy.reflekt.plugin.analysis.isReferenceArray
import io.heapy.reflekt.plugin.analysis.readOnlyClass
import io.heapy.reflekt.plugin.analysis.redundantProjection
import io.heapy.reflekt.plugin.symbols.CompilerSymbols
import io.heapy.reflekt.plugin.symbols.enumValue
import kotlin.reflect.KVariance
import org.jetbrains.kotlin.types.Variance
import org.jetbrains.kotlin.ir.builders.*
import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.expressions.impl.IrClassReferenceImpl
import org.jetbrains.kotlin.ir.expressions.impl.IrVarargImpl
import org.jetbrains.kotlin.ir.types.*
import org.jetbrains.kotlin.ir.types.impl.buildSimpleType
import org.jetbrains.kotlin.ir.types.impl.makeTypeProjection
import org.jetbrains.kotlin.ir.util.*

// Substitution can turn <U : T> into <U : Array<String>>. Ordinary IR erasure
// replaces that bound with Array<*>, losing the component of Array<U>.
private fun IrType.arrayClassType(): IrType {
    if (this is IrSimpleType && isReferenceArray()) {
        val element = arguments.single() as? IrTypeProjection ?: return this
        val nested = makeTypeProjection(element.type.arrayClassType(), element.variance)
        return buildSimpleType { arguments = listOf(nested) }
    }
    val erased = eraseTypeParameters()
    if (!erased.isReferenceArray()) return erased
    val bounds = (classifierOrNull?.owner as? IrTypeParameter)?.superTypes ?: return erased
    return (bounds.firstOrNull { it.isReferenceArray() } ?: bounds.first()).arrayClassType()
}

/** Build the parameters before their bounds so F-bounded and mutually recursive types can refer to them. */
internal class GenericTokens(
    private val symbols: CompilerSymbols,
    private val body: IrBlockBodyBuilder, private val sink: IrValueParameter, private val owner: IrClass?,
    private val method: IrSimpleFunction? = null,
) {
    private val builtins = body.context.irBuiltIns

    fun inScope(body: IrBlockBodyBuilder, input: IrValueParameter) = GenericTokens(symbols, body, input, owner, method)

    private fun reference(type: IrClass) = IrClassReferenceImpl(body.startOffset, body.endOffset,
        builtins.kClassClass.starProjectedType, type.symbol, type.symbol.starProjectedType)

    private fun invoke(name: String, vararg args: IrExpression) = body.irCall(symbols.metadataMethod(sink, name)).apply {
        arguments[0] = body.irGet(sink)
        args.forEachIndexed { index, arg -> arguments[index + 1] = arg }
    }

    private fun array(name: String, elements: List<IrExpression>) =
        body.irVararg(requireNotNull(symbols.metadataMethod(sink, name).parameters.last().varargElementType), elements)

    private fun variance(value: Variance) = body.enumValue(symbols.metadataMethod(sink, "declare").parameters.last().type,
        when (value) {
            Variance.IN_VARIANCE -> KVariance.IN
            Variance.OUT_VARIANCE -> KVariance.OUT
            Variance.INVARIANT -> KVariance.INVARIANT
        })

    fun declare(function: IrVariable? = null, inherited: InheritedSignature? = null): Boolean = with(body) {
        val parameters = method?.typeParameters ?: requireNotNull(owner).typeParameters
        val offset = if (method == null) 0 else owner?.typeParameters?.size ?: 0
        val original = inherited?.declaration
        val bounds = parameters.map { p ->
            val declared = original?.typeParameters?.getOrNull(p.index)?.superTypes
            p.superTypes.mapIndexed { index, type ->
                val bound = type.inheritedType(declared?.getOrNull(index), inherited, bound = true)
                signatureToken(bound, member = owner != null) ?: return false
            }
        }
        for (p in parameters) {
            val container = if (function == null) reference(requireNotNull(owner)) else irGet(function)
            +invoke("declare", container, irString(p.name.asString()), variance(p.variance))
        }
        bounds.forEachIndexed { i, types -> +invoke("bounds", irInt(offset + i), array("bounds", types)) }
        true
    }

    fun token(type: IrType): IrExpression? = signatureToken(type, member = false)

    fun signatureToken(type: IrType, member: Boolean): IrExpression? = with(body) {
        val simple = type as? IrSimpleType ?: return null
        when (val classifier = simple.classifier.owner) {
            is IrTypeParameter -> {
                val index = when (classifier.parent) {
                    owner -> classifier.index
                    method -> (owner?.typeParameters?.size ?: 0) + classifier.index
                    else -> return null
                }
                if (simple.nullability == SimpleTypeNullability.DEFINITELY_NOT_NULL)
                    invoke("definiteParameterType", irInt(index))
                else invoke("parameterType", irInt(index), irBoolean(simple.isMarkedNullable()))
            }
            is IrClass -> {
                val value = classToken(simple, classifier, member) ?: return null
                if (!member || !(classifier.isOptionalClassifier(sink.parent) ||
                        classifier.symbol == builtins.arrayClass && simple.hasOptionalClassifier(sink.parent))) return value
                catchAbsentClass(symbols, sink.parent, value) { error ->
                    invoke("missingType", irGet(error), irBoolean(simple.isMarkedNullable()))
                }
            }
            else -> null
        }
    }

    private fun classToken(simple: IrSimpleType, classifier: IrClass, member: Boolean): IrExpression? = with(body) {
        val javaArray = simple.hasFlexibleArrayElements()
        val projections = simple.arguments.map { arg ->
            if (arg is IrTypeProjection) {
                val kind = if (javaArray) Variance.INVARIANT else arg.variance
                invoke("projection", variance(kind), signatureToken(arg.type, member) ?: return null)
            } else invoke("projection", irNull(), irNull())
        }
        val owner = if (classifier.symbol == builtins.arrayClass) {
            classToken(simple.arrayClassType())
        } else reference(classifier)
        val mutable = builtins.readOnlyClass(classifier.symbol) != null
        val result = registeredType(simple, owner, mutable, projections)
        val marker = simple.extensionMarker()
        if (marker != null) return invoke("extensionType", result,
            irCallConstructor(requireNotNull(marker.primaryConstructor).symbol, emptyList()))
        if (classifier.symbol != builtins.nothingClass) return result
        irCall(symbols.nothingType).apply { arguments[0] = result }
    }

    private fun registeredType(
        type: IrSimpleType, owner: IrExpression, mutable: Boolean, arguments: List<IrExpression>,
    ): IrExpression = with(body) {
        val nullable = irBoolean(type.isMarkedNullable())
        val projections = array("classType", arguments)
        val redundant = type.arguments.indices.filter { type.redundantProjection(it) }
        if (redundant.isEmpty()) return invoke("classType", owner, nullable, irBoolean(mutable), projections)
        val positions = IrVarargImpl(startOffset, endOffset, builtins.intArray.defaultType, builtins.intType,
            redundant.map { irInt(it) })
        invoke("projectedClassType", owner, nullable, irBoolean(mutable), positions, projections)
    }
}
