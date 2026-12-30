package io.heapy.reflekt.plugin.analysis

import org.jetbrains.kotlin.descriptors.DescriptorVisibilities
import org.jetbrains.kotlin.ir.IrBuiltIns
import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.symbols.IrClassSymbol
import org.jetbrains.kotlin.ir.types.*
import org.jetbrains.kotlin.ir.util.*
import org.jetbrains.kotlin.types.AbstractTypeChecker
import org.jetbrains.kotlin.types.model.*
import org.jetbrains.org.objectweb.asm.Type

// JVM reflection sorts an intersection by the classifier name after substitution.
private fun IrType.boundName(): String {
    val descriptor = argumentDescriptor()
        ?: return (classifierOrNull?.owner as? IrTypeParameter)?.name?.asString().orEmpty()
    return if (descriptor.startsWith("[")) descriptor.replace('/', '.') else Type.getType(descriptor).className
}

private val boundOrder = Comparator<IrType> { a, b -> a.boundName().compareTo(b.boundName()) }

/** Full 2.5 compares Kotlin signatures while merging inherited members by name.
 * Observe the same finality tests and supertype walks in the compiler's type
 * checker. A nullability mismatch can stop it before even the first header. */
@kotlin.jvm.JvmDefaultWithoutCompatibility
private class SignatureComparison(
    private val context: IrTypeSystemContext, private val read: (IrClass) -> Unit,
) : IrTypeSystemContext {
    override val irBuiltIns get() = context.irBuiltIns

    override fun TypeConstructorMarker.parametersCount(): Int {
        (this as? IrClassSymbol)?.owner?.let(read)
        return with(context) { this@parametersCount.parametersCount() }
    }

    override fun TypeConstructorMarker.isCommonFinalClassConstructor(): Boolean {
        (this as? IrClassSymbol)?.owner?.let(read)
        return with(context) { this@isCommonFinalClassConstructor.isCommonFinalClassConstructor() }
    }

    override fun TypeConstructorMarker.supertypes(): Collection<KotlinTypeMarker> {
        (this as? IrClassSymbol)?.owner?.let(read)
        return with(context) { this@supertypes.supertypes() }
    }

    private fun equalTypes(candidate: IrType, previous: IrType): Boolean {
        // Full uses distinct JVM array classes for distinct component types.
        if (candidate.isArray() && previous.isArray()) {
            val left = (candidate as IrSimpleType).arguments.single().typeOrNull?.classOrNull
            val right = (previous as IrSimpleType).arguments.single().typeOrNull?.classOrNull
            if (left != right) return false
        }
        val state = createIrTypeCheckerState(this)
        return AbstractTypeChecker.isSubtypeOf(state, candidate, previous) &&
            AbstractTypeChecker.isSubtypeOf(state, previous, candidate)
    }

    fun compare(candidate: IrSimpleFunction, previous: IrSimpleFunction, edge: IrSimpleType? = null): Boolean {
        val parameters = candidate.typeParameters
        val replacements = previous.typeParameters.map { it.defaultType }
        fun substitute(type: IrType): IrType {
            val input = type.onEdge(edge)
            return if (parameters.isEmpty()) input else input.substitute(parameters, replacements)
        }
        for ((index, parameter) in parameters.withIndex()) {
            val bounds = previous.typeParameters[index].superTypes
            if (bounds.size != parameter.superTypes.size) return false
            val left = parameter.superTypes.map(::substitute).sortedWith(boundOrder)
            val right = bounds.sortedWith(boundOrder)
            for (i in left.indices) if (!equalTypes(left[i], right[i])) return false
        }
        for ((index, slot) in candidate.parameters.withIndex()) {
            if (slot.kind != IrParameterKind.DispatchReceiver && !equalTypes(substitute(slot.type), previous.parameters[index].type))
                return false
        }
        return true
    }

    // JVM signatures normally compare erased classes. Two inherited signatures
    // involving a class parameter are compared after substitution on the edge.
    fun compareErased(candidate: JvmCandidate, previous: JvmCandidate) {
        for ((index, slot) in candidate.method.parameters.withIndex()) {
            if (slot.kind == IrParameterKind.DispatchReceiver) continue
            val left = slot.type
            val right = previous.method.parameters[index].type
            if (left.isClassParameter() || right.isClassParameter()) {
                if (left.isPrimitiveType() != right.isPrimitiveType()) return
                if (!equalTypes(left.onEdge(candidate.edge), right.onEdge(previous.edge))) return
            } else if (left.classOrNull != right.classOrNull) return
        }
    }

    fun compareReturns(a: IrType, b: IrType) {
        val state = createIrTypeCheckerState(this)
        AbstractTypeChecker.isSubtypeOf(state, a, b)
        AbstractTypeChecker.isSubtypeOf(state, b, a)
    }
}

private fun IrType.isClassParameter() = (classifierOrNull?.owner as? IrTypeParameter)?.parent is IrClass

private fun IrType.onEdge(edge: IrSimpleType?): IrType {
    if (edge == null || edge.arguments.isEmpty()) return this
    val owner = edge.classOrNull?.owner ?: return this
    if (owner.typeParameters.size != edge.arguments.size) return this
    return substitute(owner.typeParameters, edge.arguments.map { it.typeOrNull ?: return this })
}

private data class Shape(val property: Boolean, val suspend: Boolean, val slots: Int, val parameters: Int)
private class JvmCandidate(val method: IrSimpleFunction, val edge: IrSimpleType?)

private fun IrSimpleFunction.shape() = Shape(correspondingPropertySymbol != null, isSuspend, parameters.size, typeParameters.size)

private fun IrOverridableDeclaration<*>.reader(): IrSimpleFunction? = when (this) {
    is IrSimpleFunction -> takeIf { it.isInstanceMethod() }
    is IrProperty -> getter
}

private class Overloads {
    val declared = mutableListOf<IrSimpleFunction>()
    val inherited = mutableListOf<IrSimpleFunction>()
    val headers = linkedSetOf<IrClass>()

    fun add(method: IrSimpleFunction) {
        if (DescriptorVisibilities.isPrivate(method.visibility)) return
        if (method.isFakeOverride) inherited += method else declared += method
    }

    fun resolve(name: String, parents: Map<IrSimpleType, Map<String, Overloads>>, context: IrTypeSystemContext) {
        if (declared.size < 2 && inherited.isEmpty() && parents.values.none { name in it }) return
        val comparison = SignatureComparison(context) { headers += it }
        val shapes = mutableMapOf<Shape, MutableList<IrSimpleFunction>>()
        for (method in declared) {
            val previous = shapes.getOrPut(method.shape()) { mutableListOf() }
            for (other in previous) comparison.compare(method, other)
            previous += method
        }
        val added = mutableMapOf<Shape, MutableList<JvmCandidate>>()
        for ((edge, members) in parents) {
            val methods = members[name] ?: continue
            headers.addAll(methods.headers)
            for (method in methods.declared + methods.inherited) {
                val shape = method.shape()
                if (shapes[shape]?.any { comparison.compare(method, it, edge) } == true) continue
                val previous = added.getOrPut(shape) { mutableListOf() }
                val candidate = JvmCandidate(method, edge)
                for (other in previous) comparison.compareErased(candidate, other)
                previous += candidate
            }
        }
        compareDeclared(added, comparison)
        compareIntersections(parents.keys, comparison)
    }

    // Full adds the declarations last to the set of erased JVM signatures.
    private fun compareDeclared(added: Map<Shape, List<JvmCandidate>>, comparison: SignatureComparison) {
        for (method in declared) {
            val candidates = added[method.shape()] ?: continue
            val candidate = JvmCandidate(method, null)
            for (other in candidates) comparison.compareErased(candidate, other)
        }
    }

    private fun compareIntersections(edges: Set<IrSimpleType>, comparison: SignatureComparison) {
        // K2 records the contributing declarations on each intersection override.
        for (method in inherited) {
            val originals = method.overriddenSymbols
            if (originals.size < 2) continue
            fun result(row: IrSimpleFunction) = row.returnType.onEdge(edges.firstOrNull {
                it.classOrNull?.owner == row.parentAsClass
            })
            val first = result(originals.first().owner)
            for (other in originals.drop(1)) comparison.compareReturns(first, result(other.owner))
        }
    }
}

/** Resolve the same name on each parent before testing its signatures against
 * the child's declarations. Keep the original groups for subsequent children. */
internal class OverloadHeaders(builtIns: IrBuiltIns, private val record: (IrClass) -> Unit) {
    private val context = IrTypeSystemContextImpl(builtIns)
    private val cache = mutableMapOf<IrClass, Map<String, Overloads>>()

    private fun collect(owner: IrClass): Map<String, Overloads> = cache.getOrPut(owner) {
        record(owner)
        val methods = linkedMapOf<String, Overloads>()
        val parents = owner.superTypes.filterIsInstance<IrSimpleType>().mapNotNull { edge ->
            edge.classOrNull?.owner?.let { edge to collect(it) }
        }.toMap()
        owner.forEachDeclaredMember { row ->
            val method = row.reader() ?: return@forEachDeclaredMember
            methods.getOrPut(row.name.asString(), ::Overloads).add(method)
        }
        for (parent in parents.values) for (name in parent.keys) {
            if (name !in methods) methods[name] = Overloads()
        }
        for (row in owner.declarations) {
            if (row !is IrOverridableDeclaration<*> || !row.isFakeOverride) continue
            val method = row.reader() ?: continue
            methods.getOrPut(row.name.asString(), ::Overloads).add(method)
        }
        for ((name, group) in methods) group.resolve(name, parents, context)
        methods
    }

    fun groups(owner: IrClass, include: (IrClass) -> Boolean): List<SignatureHeaders> =
        collect(owner).mapNotNull { (name, methods) ->
            if (methods.headers.isEmpty()) return@mapNotNull null
            val group = SignatureHeaders(name, false)
            methods.headers.filterTo(group.types, include)
            group.takeIf { it.types.isNotEmpty() }
        }
}
