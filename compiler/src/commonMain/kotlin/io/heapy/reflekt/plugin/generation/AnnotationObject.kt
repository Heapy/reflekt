package io.heapy.reflekt.plugin.generation

import io.heapy.reflekt.plugin.symbols.CompilerSymbols
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.backend.common.lower.DeclarationIrBuilder
import org.jetbrains.kotlin.descriptors.ClassKind
import org.jetbrains.kotlin.ir.builders.*
import org.jetbrains.kotlin.ir.builders.declarations.*
import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.expressions.*
import org.jetbrains.kotlin.ir.expressions.impl.IrCatchImpl
import org.jetbrains.kotlin.ir.types.*
import org.jetbrains.kotlin.ir.util.*
import org.jetbrains.kotlin.name.Name

/** Annotation equality is structural even if a replaced JAR removed a previously declared default. */
internal class AnnotationObject(
    private val plugin: IrPluginContext,
    private val symbols: CompilerSymbols,
    private val ctor: IrConstructor,
    private val implementation: IrClass,
    private val fields: List<IrField>,
    private val getters: List<IrSimpleFunction>,
) {
    private val builtins = plugin.irBuiltIns
    private val owner = ctor.parentAsClass
    private val literals = AnnotationLiterals(plugin, symbols, implementation)

    fun generate() {
        equality()
        hash()
        text()
    }

    private fun method(name: String, result: IrType): IrSimpleFunction =
        implementation.addFunction(name, result).apply {
            overriddenSymbols = listOf(symbols.method(builtins.anyClass.owner, name).symbol)
        }

    private fun IrBuilderWithScope.stored(self: IrValueParameter, i: Int) =
        irGetField(irGet(self), fields[i])

    private fun equality() {
        val method = method("equals", builtins.booleanType)
        val self = requireNotNull(method.dispatchReceiverParameter)
        val other = method.addValueParameter("other", builtins.anyNType)
        method.body = DeclarationIrBuilder(plugin, method.symbol).irBlockBody {
            +irIfThen(builtins.unitType, irEqeqeq(irGet(self), irGet(other)), irReturn(irTrue()))
            +irIfThen(builtins.unitType, irNotIs(irGet(other), owner.defaultType), irReturn(irFalse()))
            val peer = irTemporary(irAs(irGet(other), owner.defaultType))
            val local = irTemporary(irIs(irGet(other), implementation.defaultType))
            for ((i, parameter) in ctor.parameters.withIndex()) {
                val getter = owner.properties.firstOrNull { it.name == parameter.name }?.getter
                    ?: symbols.method(owner, parameter.name.asString())
                val read = irCall(getter).apply { arguments[0] = irGet(peer) }
                val failure = buildVariable(method, startOffset, endOffset, IrDeclarationOrigin.CATCH_PARAMETER,
                    Name.identifier("missing"), symbols.incompleteAnnotation.owner.parentAsClass.defaultType)
                val caught = IrCatchImpl(startOffset, endOffset, failure, irNull())
                val converted = jvmAnnotationValue(plugin, symbols, method, parameter.type, read)
                val theirs = irIfThenElse(builtins.anyNType, irGet(local),
                    irGetField(irAs(irGet(other), implementation.defaultType), fields[i]),
                    irTry(builtins.anyNType, converted, listOf(caught), null))
                val equal = irCall(symbols.deepEquals).apply {
                    arguments[0] = stored(self, i)
                    arguments[1] = theirs
                }
                +irIfThen(builtins.unitType, irEquals(equal, irFalse()), irReturn(irFalse()))
            }
            +irReturn(irTrue())
        }
    }

    private fun IrBuilderWithScope.elementHash(self: IrValueParameter, i: Int): IrExpression {
        val type = getters[i].returnType
        // Read the field directly. An array getter would allocate a defensive copy.
        val value = stored(self, i)
        val hash = symbols.arrayHashes[type.classOrFail]
        return if (hash == null) irCall(symbols.method(builtins.anyClass.owner, "hashCode")).apply {
            arguments[0] = irImplicitCast(value, builtins.anyType)
        } else irCall(hash).apply { arguments[0] = irAs(value, type) }
    }

    private fun hash() {
        val method = method("hashCode", builtins.intType)
        val self = requireNotNull(method.dispatchReceiverParameter)
        method.body = DeclarationIrBuilder(plugin, method.symbol).irBlockBody {
            val result = irTemporary(irInt(0), isMutable = true)
            for ((i, parameter) in ctor.parameters.withIndex()) {
                val part = irCall(builtins.intXorSymbol).apply {
                    arguments[0] = irInt(127 * parameter.name.asString().hashCode())
                    arguments[1] = elementHash(self, i)
                }
                val sum = irCall(builtins.intPlusSymbol).apply { arguments[0] = irGet(result); arguments[1] = part }
                +irIfThen(builtins.unitType, irNotEquals(stored(self, i), irNull()), irSet(result, sum))
            }
            +irReturn(irGet(result))
        }
    }

    private fun IrBuilderWithScope.joiner(prefix: IrExpression, suffix: String) =
        irCallConstructor(symbols.joinerConstructor, emptyList()).apply {
            arguments[0] = irString(", ")
            arguments[1] = prefix
            arguments[2] = irString(suffix)
        }

    private fun IrBuilderWithScope.add(target: IrVariable, value: IrExpression) =
        irCall(symbols.joinerAdd).apply { arguments[0] = irGet(target); arguments[1] = value }

    private fun IrBuilderWithScope.string(target: IrVariable) =
        irCall(symbols.joinerText).apply { arguments[0] = irGet(target) }

    private fun IrType.versionSensitive(): Boolean {
        val element = if (isArray()) (this as IrSimpleType).arguments.single().typeOrNull else this
        val symbol = element?.classOrNull ?: return false
        return symbol == builtins.kClassClass || symbol.owner.kind == ClassKind.ENUM_CLASS
    }

    // JDK-8281462 changed nested names and enum spelling in JDK 19. Select on the executing VM.
    private fun IrStatementsBuilder<*>.legacyText(): IrVariable? {
        if (owner.parent !is IrClass && ctor.parameters.none { it.type.versionSensitive() }) return null
        val feature = irCall(symbols.integerProperty).apply {
            arguments[0] = irString("java.specification.version")
            arguments[1] = irInt(0)
        }
        return irTemporary(irCall(builtins.lessFunByOperandType.getValue(builtins.intClass)).apply {
            arguments[0] = irImplicitCast(feature, builtins.intType)
            arguments[1] = irInt(19)
        })
    }

    private fun IrBuilderWithScope.typeName(value: IrExpression, legacy: IrVariable?): IrExpression {
        if (legacy == null) return irCall(symbols.javaTypeName).apply { arguments[0] = value }
        return irBlock(resultType = builtins.stringType) {
            val type = irTemporary(value)
            val canonical = irCall(symbols.javaCanonicalName).apply { arguments[0] = irGet(type) }
            val name = irCall(symbols.nonNullText).apply {
                arguments[0] = canonical
                arguments[1] = irString("<no canonical name>")
            }
            +irIfThenElse(builtins.stringType, irGet(legacy), typeName(irGet(type), null), name)
        }
    }

    private fun text() {
        val method = method("toString", builtins.stringType)
        val self = requireNotNull(method.dispatchReceiverParameter)
        val annotationType = symbols.method(implementation, "annotationType")
        method.body = DeclarationIrBuilder(plugin, method.symbol).irBlockBody {
            val legacy = legacyText()
            val type = typeName(irCall(annotationType).apply { arguments[0] = irGet(self) }, legacy.takeIf { owner.parent is IrClass })
            val prefix = irConcat().apply { arguments += irString("@"); arguments += type; arguments += irString("(") }
            val result = irTemporary(joiner(prefix, ")"))
            for ((i, parameter) in ctor.parameters.withIndex()) {
                val name = parameter.name.asString()
                val label = irString("$name=")
                val key = if (name != "value") label else ctor.parameters.indices.filter { it != i }
                    .fold(irString("") as IrExpression) { next, j ->
                        irIfNull(builtins.stringType, stored(self, j), next, irString("value="))
                    }
                val value = irAs(stored(self, i), getters[i].returnType)
                val entry = irConcat().apply { arguments += key; arguments += render(value, legacy) }
                +irIfThen(builtins.unitType, irNotEquals(stored(self, i), irNull()), add(result, entry))
            }
            +irReturn(string(result))
        }
    }

    private fun IrBuilderWithScope.render(value: IrExpression, legacy: IrVariable?): IrExpression {
        val type = value.type
        val element = if (type.isArray()) (type as IrSimpleType).arguments.single().typeOrNull
            else type.classOrNull?.let { builtins.primitiveArrayElementTypes[it] }
        if (element != null) return renderArray(value, element, legacy)
        if (type.classOrNull == symbols.javaClassGetter.owner.returnType.classOrNull)
            return irConcat().apply { arguments += typeName(value, legacy); arguments += irString(".class") }
        if (legacy != null && type.classOrNull?.owner?.kind == ClassKind.ENUM_CLASS) {
            return irBlock(resultType = builtins.stringType) {
                val entry = irTemporary(value)
                val name = irCall(symbols.enumName).apply { arguments[0] = irGet(entry) }
                +irIfThenElse(builtins.stringType, irGet(legacy), literals.render(this, irGet(entry)), name)
            }
        }
        return literals.render(this, value)
    }

    private fun IrBuilderWithScope.renderArray(value: IrExpression, element: IrType, legacy: IrVariable?) =
        irBlock(resultType = builtins.stringType) {
            val input = irTemporary(value)
            val array = value.type.classOrFail.owner
            val size = requireNotNull(array.properties.single { it.name.asString() == "size" }.getter)
            val length = irCall(size).apply { arguments[0] = irGet(input) }
            val index = irTemporary(irInt(0), isMutable = true)
            val result = irTemporary(joiner(irString("{"), "}"))
            +irWhile().apply {
                condition = irNotEquals(irGet(index), length)
                body = irBlock {
                    val item = irCall(symbols.method(array, "get").symbol, element).apply {
                        arguments[0] = irGet(input)
                        arguments[1] = irGet(index)
                    }
                    +add(result, render(item, legacy))
                    +irSet(index, irCall(builtins.intPlusSymbol).apply {
                        arguments[0] = irGet(index)
                        arguments[1] = irInt(1)
                    })
                }
            }
            +string(result)
        }
}
