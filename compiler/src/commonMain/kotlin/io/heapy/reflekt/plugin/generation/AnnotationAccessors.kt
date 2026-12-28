package io.heapy.reflekt.plugin.generation

import io.heapy.reflekt.plugin.analysis.containsPrivateType
import io.heapy.reflekt.plugin.analysis.IndexScope
import io.heapy.reflekt.plugin.analysis.hiddenFacts
import io.heapy.reflekt.plugin.symbols.CompilerSymbols
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.backend.common.lower.DeclarationIrBuilder
import org.jetbrains.kotlin.descriptors.ClassKind
import org.jetbrains.kotlin.ir.builders.*
import org.jetbrains.kotlin.ir.builders.declarations.*
import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.types.IrType
import org.jetbrains.kotlin.ir.types.typeWith
import org.jetbrains.kotlin.ir.util.*
import org.jetbrains.kotlin.name.Name

/** Emit in the declaring file, even if only a future incremental round will compile a query.
 * A separate holder avoids running the annotated class's initializer on a metadata read. */
internal class AnnotationAccessors(
    private val plugin: IrPluginContext, symbols: CompilerSymbols, index: IndexScope,
    private val members: MemberGenerator, owners: List<IrClass>,
) {
    private val readers = mutableMapOf<IrClass, IrSimpleFunction?>()

    init {
        // A default can itself use another annotation's private default in a different file.
        // Declare all readers first so their bodies never depend on source file order.
        val (defaults, annotated) = owners.partition { it.kind == ClassKind.ANNOTATION_CLASS }
        for (type in defaults) symbols.annotationDefaults[type] = plugin.defaultMethods(type)
        for (type in defaults) {
            for ((parameter, method) in symbols.annotationDefaults.getValue(type)) {
                val builder = DeclarationIrBuilder(plugin, method.symbol)
                val generator = AnnotationGenerator(plugin, symbols, index, method, null)
                method.body = builder.irBlockBody { +irReturn(generator.declaredDefault(builder, parameter)) }
            }
        }
        for (type in annotated) readers[type] = build(type)
    }

    fun reader(owner: IrClass, fromBinary: Boolean): IrSimpleFunction? =
        if (fromBinary) readers.getOrPut(owner) { build(owner) } else readers[owner]

    private fun build(owner: IrClass): IrSimpleFunction? {
        val holder = plugin.annotationHolder(owner)
        val method = plugin.reader(holder, "read", plugin.irBuiltIns.listClass.typeWith(plugin.irBuiltIns.annotationType))
        val file = owner.fileOrNull ?: return method
        val builder = DeclarationIrBuilder(plugin, method.symbol)
        val value = members.annotations(builder, method, owner) ?: return null
        method.body = builder.irBlockBody { +irReturn(value) }
        file.declarations += holder
        return method
    }
}

internal fun IrPluginContext.defaultReader(
    symbols: CompilerSymbols, owner: IrClass, parameter: IrValueParameter,
): IrSimpleFunction? {
    val methods = symbols.annotationDefaults[owner]
    if (methods != null) return methods[parameter]
    if (!hiddenFacts(owner).annotationAccessor) return null
    return symbols.annotationDefaults.getOrPut(owner) { defaultMethods(owner) }[parameter]
}

private fun IrPluginContext.defaultMethods(
    owner: IrClass,
): Map<IrValueParameter, IrSimpleFunction> {
    val holder = annotationHolder(owner)
    owner.fileOrNull?.declarations?.add(holder)
    // One restricted field does not require routing an unrelated public field through this holder.
    return requireNotNull(owner.primaryConstructor).parameters.filter {
        it.defaultValue?.expression?.containsPrivateType() == true
    }.associateWith {
        reader(holder, "read_" + it.name.asString(), it.type)
    }
}

private val annotationOrigin = IrDeclarationOriginImpl("REFLEKT_ANNOTATIONS", isSynthetic = true)

internal fun annotationHolderName(owner: IrClass, prefix: String): Name =
    Name.identifier("${prefix}_" + generatedSuffix(requireNotNull(owner.fqNameWhenAvailable).asString()))

internal fun IrPluginContext.annotationHolder(owner: IrClass, prefix: String = "ReflektAnnotations"): IrClass {
    return irFactory.buildClass {
        name = annotationHolderName(owner, prefix)
        origin = if (owner.fileOrNull == null) IrDeclarationOrigin.IR_EXTERNAL_DECLARATION_STUB else annotationOrigin
    }.apply {
        parent = owner.getPackageFragment()
        superTypes = listOf(irBuiltIns.anyType)
        createThisReceiverParameter()
    }
}

internal fun IrPluginContext.reader(holder: IrClass, label: String, result: IrType): IrSimpleFunction =
    irFactory.buildFun {
        name = Name.identifier(label)
        returnType = result
        origin = holder.origin
    }.apply {
        parent = holder
        holder.declarations += this
    }
