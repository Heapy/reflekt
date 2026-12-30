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
import org.jetbrains.kotlin.ir.expressions.impl.IrVarargImpl
import org.jetbrains.kotlin.ir.types.*
import org.jetbrains.kotlin.ir.util.*

private const val ROWS_PER_METHOD = 48

private val storedOperations = ClassOperation.entries.filter { it.stored }

/** A missing private declaration invalidates the owner's queries but cannot reach its subclasses. */
private class MemberCoverage(private val group: Int) {
    private var complete = true
    private var declared = true
    private var inheritable = true

    fun record(member: IrOverridableDeclaration<*>, emitted: Boolean): Boolean {
        if (!emitted) {
            complete = false
            if (!member.isFakeOverride) declared = false
            if (!DescriptorVisibilities.isPrivate(member.visibility)) inheritable = false
        }
        return emitted
    }

    fun mask(hidden: Boolean): Int = when {
        complete && !hidden -> group
        declared -> group shl DECLARED_SHIFT
        inheritable && !hidden -> group shl INHERITABLE_SHIFT
        else -> 0
    }
}

/** Keep reflective operations in a separate lazy initializer for each indexed class. */
internal class MetadataGenerator(
    private val plugin: IrPluginContext,
    private val symbols: CompilerSymbols, private val index: IndexScope,
    disabled: Set<Optimization>, shared: SharedReferenceGenerator?,
) {
    private val compact = Optimization.COMPACT_METADATA !in disabled
    private val builtins = plugin.irBuiltIns
    private val members = MemberGenerator(plugin, symbols, index)
    private val registrations = CallableMetadataGenerator(plugin, symbols, members, disabled, shared)

    private fun IrBlockBodyBuilder.emit(
        parent: IrSimpleFunction, sink: IrValueParameter, target: IrFunction, property: IrProperty? = null,
        generic: GenericTokens? = null,
    ): Boolean {
        if (!registrations.generate(this, parent, sink, target, property, generic)) return false
        if (target is IrSimpleFunction && target.isFakeOverride && target.overriddenSymbols.size > 1 &&
            property?.setter != target && index.linksMembers(target.parentAsClass)) {
            val owners = target.overriddenSymbols.mapTo(mutableSetOf()) { it.owner.parentAsClass.symbol }
            val edges = target.parentAsClass.superTypes.mapIndexedNotNull { ordinal, type ->
                if (type.classOrNull in owners) irInt(ordinal) else null
            }
            val inheritedFrom = symbols.metadataMethod(sink, "inheritedFrom")
            +irCall(inheritedFrom).apply {
                arguments[0] = irGet(sink)
                arguments[1] = IrVarargImpl(startOffset, endOffset, inheritedFrom.parameters.last().type, builtins.intType, edges)
            }
        }
        return true
    }

    fun property(builder: IrBuilderWithScope, parent: IrSimpleFunction, target: IrProperty) =
        members.property(builder, parent, target)

    fun topLevelProperty(builder: IrBuilderWithScope, parent: IrSimpleFunction, target: IrProperty) =
        builder.lambda(plugin, parent, symbols.links(parent).index.builder.defaultType, builtins.unitType) { initializer, sink ->
            emit(initializer, sink, requireNotNull(target.getter), target)
            target.setter?.let { emit(initializer, sink, it, target) }
        }

    fun topLevel(builder: IrBuilderWithScope, parent: IrSimpleFunction, target: IrSimpleFunction) =
        builder.lambda(plugin, parent, symbols.links(parent).index.builder.defaultType, builtins.unitType) { initializer, sink -> emit(initializer, sink, target) }

    fun constructors(builder: IrBuilderWithScope, parent: IrSimpleFunction, owner: IrClass): IrExpression? {
        if (owner.kind != ClassKind.CLASS || owner.modality !in setOf(Modality.OPEN, Modality.FINAL) ||
            owner.isInner || owner.typeParameters.isNotEmpty() ||
            index.annotationAccess(owner.file).needsAnnotationScan(owner)) return null
        return builder.lambda(plugin, parent, symbols.links(parent).index.builder.defaultType, builtins.unitType) { initializer, sink ->
            emitConstructors(initializer, sink, owner, null, true)
        }
    }

    private fun IrBlockBodyBuilder.store(sink: IrValueParameter, operation: ClassOperation, value: IrExpression) {
        +irCall(symbols.metadataMethod(sink, operation.kotlinName)).apply {
            arguments[0] = irGet(sink)
            arguments[1] = value
        }
    }

    private fun IrBlockBodyBuilder.markComplete(sink: IrValueParameter, mask: Int) {
        if (mask != 0) +irCall(symbols.metadataMethod(sink, "complete")).apply {
            arguments[0] = irGet(sink)
            arguments[1] = irInt(mask)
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
        builder.lambda(plugin, parent, symbols.links(parent).index.builder.defaultType, builtins.unitType) { initializer, sink ->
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
            emitFieldAnnotations(initializer, sink, owner, allowInline)
            emitMembers(initializer, sink, owner, generic, allowInline)
        }

    // Field order follows the source declarations, before sorting the callable table.
    private fun IrBlockBodyBuilder.emitFieldAnnotations(
        initializer: IrSimpleFunction, sink: IrValueParameter, owner: IrClass, allowInline: Boolean,
    ) {
        val access = index.annotationAccess(owner.file)
        if (!access.needsAnnotationScan(owner)) return
        val fields = owner.declarations.mapNotNull { (it as? IrProperty)?.backingField?.takeIf(access::mayInitializeEnum) }
        if (fields.isEmpty()) return
        val list = builtins.listClass.typeWith(builtins.annotationType)
        emitRows(initializer, sink, null, allowInline, "fields", fields) { enclosing, input, _, field ->
            val read = typedSupplier(plugin, enclosing, list) { fn -> members.annotations(this, fn, field) }
                ?: return@emitRows false
            +irCall(symbols.metadataMethod(input, "fieldAnnotations")).apply {
                arguments[0] = irGet(input)
                arguments[1] = read
            }
            true
        }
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
            factory.prepareDefaults(plugin, symbols, owner, defaults)
        }
        if (defaults.isEmpty()) return
        val read = lambda(plugin, initializer, builtins.stringType, builtins.anyNType) { parent, name ->
            if (method == null) defaultReader(parent, name, defaults)
            else +irReturn(irCall(method).apply { arguments[0] = irGet(name) })
        }
        +irCall(symbols.metadataMethod(sink, "annotationDefaults")).apply {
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
        emitSignatureHeaders(sink, owner)
        if (compact && owner.hasPlainClassFacts(plugin)) {
            +irCall(symbols.metadataMethod(sink, "plainClass")).apply {
                arguments[0] = irGet(sink)
                arguments[1] = ownerToken(owner)
            }
            return
        }
        val tokens = generic ?: parentTokens(owner, sink)
        val token = tokens?.let { it::token }
        val branches = members.lower(this, initializer, owner, null, ClassOperation.ALL_SUPERTYPES, token)
        for (operation in storedOperations) {
            if (operation == ClassOperation.ANNOTATIONS && owner.needsAnnotationReader()) {
                emitAnnotationReader(initializer, sink, owner)
                continue
            }
            // Complete branches already include the direct parent. Emit it separately only as a partial result.
            if (operation == ClassOperation.SUPERTYPES && branches != null) continue
            val value = if (operation == ClassOperation.ALL_SUPERTYPES) branches
                else members.lower(this, initializer, owner, null, operation, token)
            if (value != null) store(sink, operation, value)
            else if (operation == ClassOperation.NESTED_CLASSES) emitNestedHeaders(sink, owner)
        }
        if (index.linksMembers(owner)) emitValueArguments(initializer, sink, owner)
    }

    // typeOf erases receiver markers even on concrete parent arguments.
    private fun IrBlockBodyBuilder.parentTokens(owner: IrClass, sink: IrValueParameter): GenericTokens? =
        if (owner.typeParameters.isEmpty() && owner.superTypes.any { it.hasTypeMarkers() })
            GenericTokens(symbols, this, sink, owner) else null

    private fun IrClass.needsAnnotationReader() =
        hasClassAnnotationTable() && index.annotationAccess(file).mayInitializeEnum(this)

    private fun IrBlockBodyBuilder.emitSignatureHeaders(sink: IrValueParameter, owner: IrClass) {
        for (group in index.annotationAccess(owner.file).signatureHeaders(owner)) {
            val element = builtins.kClassClass.starProjectedType
            var guarded = false
            val rows = group.types.map { type ->
                val value = ownerToken(type)
                if (!type.isOptionalClassifier(sink.parent)) value else {
                    guarded = true
                    isolate(symbols, sink.parent, type, value, irNull(element.makeNullable()))
                }
            }
            val types = literalList(plugin, symbols, element, rows, guarded)
            +irCall(symbols.metadataMethod(sink, "signatureHeaders")).apply {
                arguments[0] = irGet(sink)
                arguments[1] = irString(group.name)
                arguments[2] = irBoolean(group.property)
                arguments[3] = types
            }
        }
    }

    // The provider is emitted in the declaring file. Keep private tokens here,
    // never in a consuming file where they can be inaccessible or absent from IR.
    private fun IrBlockBodyBuilder.emitNestedHeaders(sink: IrValueParameter, owner: IrClass) {
        if (index.annotationAccess(owner.file).classLookup(owner) and CLASS_NESTED_ANNOTATIONS == 0) return
        val nested = literalList(plugin, symbols, builtins.kClassClass.starProjectedType, owner.nestedTypes().map { ownerToken(it) })
        +irCall(symbols.metadataMethod(sink, "nestedClassHeaders")).apply {
            arguments[0] = irGet(sink)
            arguments[1] = nested
            arguments[2] = owner.companionDeclaration()?.let { ownerToken(it) } ?: irNull(symbol.owner.parameters[2].type)
        }
    }

    private fun IrBlockBodyBuilder.emitAnnotationReader(
        initializer: IrSimpleFunction, sink: IrValueParameter, owner: IrClass,
    ) {
        val list = builtins.listClass.typeWith(builtins.annotationType)
        val reader = typedSupplier(plugin, initializer, list) { fn -> members.annotations(this, fn, owner) } ?: return
        +irCall(symbols.metadataMethod(sink, "deferredClassAnnotations")).apply {
            arguments[0] = irGet(sink)
            arguments[1] = reader
        }
    }

    // A replacement parent can add a method taking T. Record the representation at
    // the edge that binds T, even if none of today's methods consume it.
    private fun IrBlockBodyBuilder.emitValueArguments(
        initializer: IrSimpleFunction, sink: IrValueParameter, owner: IrClass,
    ) {
        for (edge in owner.superTypes) {
            for (argument in (edge as? IrSimpleType)?.arguments.orEmpty()) {
                val type = (argument as? IrTypeProjection)?.type?.makeNotNull() ?: continue
                if (!type.unboxesValue()) continue
                +irCall(symbols.metadataMethod(sink, "valueArgument")).apply {
                    arguments[0] = irGet(sink)
                    arguments[1] = classToken(type)
                    arguments[2] = irBoolean(type.makeNullable().unboxesValue())
                    arguments[3] = supplier(plugin, initializer) {
                        valueClassZero(type.eraseTypeParameters(), builtins.anyType)
                    }
                }
            }
        }
    }

    private fun IrBlockBodyBuilder.emitMembers(
        initializer: IrSimpleFunction, sink: IrValueParameter, owner: IrClass, generic: GenericTokens?, allowInline: Boolean,
    ) {
        val rows = owner.declarations.filterIsInstanceTo(ArrayList<IrOverridableDeclaration<*>>())
        owner.sortMembers(rows)
        val functions = MemberCoverage(COMPLETE_FUNCTIONS)
        val properties = MemberCoverage(COMPLETE_PROPERTIES)
        emitRows(initializer, sink, generic, allowInline, "members", rows) { enclosing, input, tokens, member ->
            val emitted = when (member) {
                is IrSimpleFunction -> !member.isInstanceMethod() || member.supportsMethodIndex() &&
                    member !in index.parentRows && emit(enclosing, input, member, generic = tokens)
                is IrProperty -> member !in index.parentRows && emitProperty(enclosing, input, tokens, member)
            }
            val coverage = if (member is IrSimpleFunction) functions else properties
            coverage.record(member, emitted)
        }
        val hidden = index.missingInternals(owner)
        // Full 2.5 distinguishes an inherited internal method from a public Java namesake.
        val missingMethod = hidden.any {
            it.member is IrSimpleFunction && (it.javaShadow == null || lookupJvmMethodAnnotations)
        }
        val missingProperty = hidden.any { it.member is IrProperty }
        markComplete(sink, functions.mask(missingMethod) or
            properties.mask(missingProperty))
    }

    private fun IrBlockBodyBuilder.emitProperty(
        enclosing: IrSimpleFunction, sink: IrValueParameter, generic: GenericTokens?, property: IrProperty,
    ): Boolean {
        if (!property.supportsPropertyIndex()) return false
        val getter = requireNotNull(property.getter)
        if (getter.dispatchReceiverParameter == null) return true
        val setter = property.reflectiveSetter()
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
