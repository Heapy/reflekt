package io.heapy.reflekt.plugin.generation

import io.heapy.reflekt.model.*
import io.heapy.reflekt.Optimization
import io.heapy.reflekt.plugin.optimization.hasPlainClassFacts
import io.heapy.reflekt.plugin.symbols.CompilerSymbols
import io.heapy.reflekt.plugin.analysis.*
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.backend.common.lower.DeclarationIrBuilder
import org.jetbrains.kotlin.descriptors.*
import org.jetbrains.kotlin.ir.builders.*
import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.expressions.*
import org.jetbrains.kotlin.ir.expressions.impl.IrClassReferenceImpl
import org.jetbrains.kotlin.ir.types.*
import org.jetbrains.kotlin.ir.util.*

private const val ROWS_PER_METHOD = 48

private val storedOperations = ClassOperation.entries.filter { it.stored }

/** Keep reflective operations in a separate lazy initializer for each indexed class. */
internal class MetadataGenerator(
    private val plugin: IrPluginContext,
    private val symbols: CompilerSymbols, private val index: IndexScope,
    disabled: Set<Optimization>, shared: SharedReferenceGenerator?,
) {
    private val compact = Optimization.COMPACT_METADATA !in disabled
    private val builtins = plugin.irBuiltIns
    private val members = MemberGenerator(plugin, symbols, index)
    private val complete = symbols.metadataMethod("complete")
    private val registrations = CallableMetadataGenerator(plugin, symbols, members, disabled, shared)

    private fun IrBlockBodyBuilder.emit(
        parent: IrSimpleFunction, sink: IrValueParameter, target: IrFunction, property: IrProperty? = null,
        generic: GenericTokens? = null,
    ) = registrations.generate(this, parent, sink, target, property, generic)

    fun property(builder: IrBuilderWithScope, parent: IrSimpleFunction, target: IrProperty) =
        members.property(builder, parent, target)

    fun topLevelProperty(builder: IrBuilderWithScope, parent: IrSimpleFunction, target: IrProperty) =
        builder.lambda(plugin, parent, symbols.metadataBuilder.defaultType, builtins.unitType) { initializer, sink ->
            emit(initializer, sink, requireNotNull(target.getter), target)
            target.setter?.let { emit(initializer, sink, it, target) }
        }

    fun topLevel(builder: IrBuilderWithScope, parent: IrSimpleFunction, target: IrSimpleFunction) =
        builder.lambda(plugin, parent, symbols.metadataBuilder.defaultType, builtins.unitType) { initializer, sink -> emit(initializer, sink, target) }

    fun constructors(builder: IrBuilderWithScope, parent: IrSimpleFunction, owner: IrClass): IrExpression? {
        if (owner.kind != ClassKind.CLASS || owner.modality !in setOf(Modality.OPEN, Modality.FINAL) ||
            owner.isInner || owner.typeParameters.isNotEmpty()) return null
        return builder.lambda(plugin, parent, symbols.metadataBuilder.defaultType, builtins.unitType) { initializer, sink ->
            emitConstructors(initializer, sink, owner, null, true)
        }
    }

    private fun IrBlockBodyBuilder.store(sink: IrValueParameter, operation: ClassOperation, value: IrExpression) {
        +irCall(symbols.metadataMethod(operation.kotlinName)).apply {
            arguments[0] = irGet(sink)
            arguments[1] = value
        }
    }

    private fun IrBuilderWithScope.separatesJvmMethods(): IrExpression {
        val companion = symbols.currentVersion.parentAsClass
        val version = irCall(symbols.currentVersion).apply {
            arguments[0] = irGetObjectValue(companion.defaultType, companion.symbol)
        }
        return irCall(symbols.versionAtLeast).apply {
            arguments[0] = version
            arguments[1] = irInt(2)
            arguments[2] = irInt(5)
        }
    }

    private fun IrBlockBodyBuilder.markComplete(sink: IrValueParameter, mask: Int, javaShadow: Boolean = false) {
        if (mask != 0) +irCall(complete).apply {
            arguments[0] = irGet(sink)
            arguments[1] = if (!javaShadow) irInt(mask) else irIfThenElse(
                builtins.intType, separatesJvmMethods(),
                irInt(mask and COMPLETE_FUNCTIONS.inv() or COMPLETE_DECLARED_FUNCTIONS), irInt(mask),
            )
        }
    }

    private fun IrBlockBodyBuilder.emitConstructors(
        initializer: IrSimpleFunction, sink: IrValueParameter, owner: IrClass, generic: GenericTokens?, allowInline: Boolean,
    ) {
        if (owner.primaryConstructor == null) markComplete(sink, COMPLETE_PRIMARY)
        val complete = emitRows(initializer, sink, generic, allowInline, "constructors", owner.constructors.toList()) { fn, input, tokens, ctor ->
            canGenerateInvoker(ctor) && emit(fn, input, ctor, generic = tokens)
        }
        if (complete) markComplete(sink, COMPLETE_CONSTRUCTORS)
    }

    fun generate(builder: IrBuilderWithScope, parent: IrSimpleFunction, owner: IrClass, separateConstructors: Boolean) =
        builder.lambda(plugin, parent, symbols.metadataBuilder.defaultType, builtins.unitType) { initializer, sink ->
            val tokens = if (owner.typeParameters.isEmpty() || owner.isInner) null else GenericTokens(symbols, this, sink, owner)
            val generic = tokens?.takeIf { it.declare() }
            emitClassFacts(initializer, sink, owner, generic)
            if (owner.kind == ClassKind.ANNOTATION_CLASS) emitDefaults(initializer, sink, owner)
            if ((tokens != null && generic == null) || !owner.supportsCallableIndex()) return@lambda
            val allowInline = owner.canInlineTables(separateConstructors)
            if (owner.kind == ClassKind.CLASS && owner.modality in setOf(Modality.OPEN, Modality.FINAL)) {
                if (!separateConstructors) emitConstructors(initializer, sink, owner, generic, allowInline)
            } else if (owner.kind != ClassKind.CLASS && owner.kind != ClassKind.ENUM_CLASS) {
                markComplete(sink, COMPLETE_PRIMARY or COMPLETE_CONSTRUCTORS)
            }
            if (owner.kind == ClassKind.ENUM_CLASS) emitEnumStatics(initializer, sink, owner)
            emitMembers(initializer, sink, owner, generic, allowInline)
        }

    // Evaluate only the requested default. An enum initializer may itself query a provider.
    private fun IrBlockBodyBuilder.emitDefaults(initializer: IrSimpleFunction, sink: IrValueParameter, owner: IrClass) {
        val defaults = owner.primaryConstructor?.parameters.orEmpty().filter { it.defaultValue != null }
        val factory = owner.annotationConstructor()?.let { plugin.annotationFactory(symbols, it) }
        val method = factory?.default
        if (method != null) {
            method.body = DeclarationIrBuilder(plugin, method.symbol).irBlockBody {
                defaultReader(method, method.parameters.single(), defaults)
            }
        }
        if (defaults.isEmpty()) return
        val read = lambda(plugin, initializer, builtins.stringType, builtins.anyNType) { parent, name ->
            if (method == null) defaultReader(parent, name, defaults)
            else +irReturn(irCall(method).apply { arguments[0] = irGet(name) })
        }
        +irCall(symbols.metadataMethod("annotationDefaults")).apply {
            arguments[0] = irGet(sink)
            arguments[1] = read
        }
    }

    private fun IrBlockBodyBuilder.defaultReader(
        parent: IrSimpleFunction, name: IrValueParameter, defaults: List<IrValueParameter>,
    ) {
        val annotations = AnnotationGenerator(plugin, symbols, index, parent, null)
        for (parameter in defaults) {
            val value = annotations.declaredDefault(this, parameter)
            +irIfThen(builtins.unitType, irEquals(irGet(name), irString(parameter.name.asString())),
                irReturn(irImplicitCast(value, builtins.anyType)))
        }
        +irReturn(irNull())
    }

    private fun IrBlockBodyBuilder.emitClassFacts(
        initializer: IrSimpleFunction, sink: IrValueParameter, owner: IrClass, generic: GenericTokens?,
    ) {
        if (compact && owner.hasPlainClassFacts(plugin)) {
            +irCall(symbols.metadataMethod("plainClass")).apply {
                arguments[0] = irGet(sink)
                arguments[1] = ownerToken(owner)
            }
            return
        }
        // typeOf erases receiver markers even on concrete parent arguments.
        val tokens = generic ?: if (owner.typeParameters.isEmpty() && owner.superTypes.any { it.hasExtensionType() })
            GenericTokens(symbols, this, sink, owner) else null
        val token = tokens?.let { it::token }
        val branches = members.lower(this, initializer, owner, null, ClassOperation.ALL_SUPERTYPES, token)
        for (operation in storedOperations) {
            // Complete branches already include the direct parent. Emit it separately only as a partial result.
            if (operation == ClassOperation.SUPERTYPES && branches != null) continue
            val value = if (operation == ClassOperation.ALL_SUPERTYPES) branches
                else members.lower(this, initializer, owner, null, operation, token)
            if (value != null) store(sink, operation, value)
        }
    }

    private fun IrBlockBodyBuilder.emitMembers(
        initializer: IrSimpleFunction, sink: IrValueParameter, owner: IrClass, generic: GenericTokens?, allowInline: Boolean,
    ) {
        val rows = owner.declarations.filterIsInstanceTo(ArrayList<IrOverridableDeclaration<*>>())
        owner.sortMembers(rows)
        val missing = ArrayList<IrOverridableDeclaration<*>>(0)
        emitRows(initializer, sink, generic, allowInline, "members", rows) { enclosing, input, tokens, member ->
            val emitted = when (member) {
                is IrSimpleFunction -> !member.isInstanceMethod() || member.supportsMethodIndex() &&
                    member !in index.parentRows && emit(enclosing, input, member, generic = tokens)
                is IrProperty -> member !in index.parentRows && emitProperty(enclosing, input, tokens, member)
            }
            if (!emitted) missing.add(member)
            emitted
        }
        val hidden = index.missingInternals(owner)
        val functions = when {
            missing.any { it is IrSimpleFunction && !it.isFakeOverride } -> 0
            missing.any { it is IrSimpleFunction } || hidden.any { it.member is IrSimpleFunction && it.javaShadow == null } ->
                COMPLETE_DECLARED_FUNCTIONS
            else -> COMPLETE_FUNCTIONS
        }
        val properties = when {
            missing.any { it is IrProperty && !it.isFakeOverride } -> 0
            missing.any { it is IrProperty } || hidden.any { it.member is IrProperty } -> COMPLETE_DECLARED_PROPERTIES
            else -> COMPLETE_PROPERTIES
        }
        markComplete(sink, functions or properties, functions == COMPLETE_FUNCTIONS && hidden.any { it.javaShadow != null })
    }
    private fun IrBlockBodyBuilder.emitProperty(
        enclosing: IrSimpleFunction, sink: IrValueParameter, generic: GenericTokens?, property: IrProperty,
    ): Boolean {
        if (!property.supportsPropertyIndex()) return false
        val getter = requireNotNull(property.getter)
        if (getter.dispatchReceiverParameter == null) return true
        val setter = property.setter
        val read = emit(enclosing, sink, getter, property, generic)
        return if (setter == null) read else emit(enclosing, sink, setter, property, generic) && read
    }

    /** Keep each method within both the row count and payload limits. */
    private fun <T : IrDeclaration> IrBlockBodyBuilder.emitRows(
        initializer: IrSimpleFunction, sink: IrValueParameter, generic: GenericTokens?,
        allowInline: Boolean, name: String, rows: List<T>,
        emit: IrBlockBodyBuilder.(IrSimpleFunction, IrValueParameter, GenericTokens?, T) -> Boolean,
    ): Boolean {
        var complete = true
        registrationBatches(plugin, initializer, sink, name, rows.size, allowInline, { rows.batchEnd(it, ROWS_PER_METHOD) }) {
                part, input, start, end ->
            val tokens = if (part === initializer) generic else generic?.inScope(this, input)
            for (i in start until end) if (!emit(part, input, tokens, rows[i])) complete = false
        }
        return complete
    }

    private fun IrBlockBodyBuilder.emitEnumStatics(initializer: IrSimpleFunction, sink: IrValueParameter, owner: IrClass) {
        val functions = owner.declarations.filterIsInstance<IrSimpleFunction>().filter {
            it.dispatchReceiverParameter == null && it.name.asString() in setOf("values", "valueOf")
        }
        val entries = owner.declarations.filterIsInstance<IrProperty>().singleOrNull {
            it.getter?.dispatchReceiverParameter == null && it.name.asString() == "entries"
        } ?: return
        val getter = entries.getter ?: return
        if (functions.size != 2 || !functions.all { emit(initializer, sink, it) }) return
        if (emit(initializer, sink, getter, entries)) markComplete(sink, COMPLETE_STATICS)
    }
}

internal fun IrBuilderWithScope.ownerToken(owner: IrClass) = classToken(owner.symbol.starProjectedType)

internal fun IrBuilderWithScope.classToken(type: IrType) = IrClassReferenceImpl(
    startOffset, endOffset, context.irBuiltIns.kClassClass.starProjectedType, checkNotNull(type.classOrNull), type,
)
