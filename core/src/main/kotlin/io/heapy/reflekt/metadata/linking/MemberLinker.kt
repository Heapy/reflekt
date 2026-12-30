package io.heapy.reflekt.metadata.linking

import io.heapy.reflekt.invocation.*
import io.heapy.reflekt.metadata.*
import io.heapy.reflekt.model.*
import io.heapy.reflekt.types.graph.TypeLookup
import io.heapy.reflekt.types.graph.resolveSubtype
import java.util.Collections
import kotlin.jvm.internal.*
import kotlin.reflect.*

// One substitution per direct edge for both coverage checks and row projection.
private typealias BoundParent = Pair<ClassMetadata, Map<KTypeParameter, KTypeProjection>>

/** A compiled fake override describes the dependency as it was at compile time. Reuse its
 * typed handle, but select the installed declaration and call body before publishing the table. */
context(_: TypeLookup)
internal fun MetadataBuilder.bindParents(
    type: KClass<*>, modifiers: ClassModifiers, edges: List<KType>, lookup: TypeLookup,
) {
    val parents = arrayOfNulls<BoundParent>(edges.size)
    var mask = MEMBER_GROUPS
    var resolved = false
    for ((i, edge) in edges.withIndex()) {
        val base = edge.classifier as? KClass<*> ?: return
        if (base == Any::class) continue
        if (base == type || !base.java.isAssignableFrom(type.java)) return
        val table = lookup(base)
        if (table == null) {
            // A replaceable ancestor can gain members even if the compiler saw an empty interface.
            if (base.java.classLoader != null) complete(UNINDEXED_PARENT)
            if (!base.java.isInterface || !modifiers.has(CLASS_MARKER_INTERFACES)) mask = 0
            continue
        }
        val arguments = table.typeParameters?.bind(edge.arguments)
        val groups = if (arguments == null) table.completeness and UNINDEXED_PARENT else table.inheritableGroups
        restrictMembers(groups)
        mask = mask and groups
        if (arguments != null) {
            resolved = true
            parents[i] = BoundParent(table, arguments)
        }
    }
    if (resolved) mergeParents(type, parents, mask, modifiers)
}

// Rebinding gives every reference the child as its owner. A same-key merge can
// keep an abstract interface property even when the class supplies a var. Save
// the actual implementation until all other JVM keys have been compared.
private class ParentProjection(
    type: KClass<*>, modifiers: ClassModifiers, private val values: Map<KClass<*>, ValueArgument>?,
) {
    val jvmDispatch = modifiers.has(CLASS_JVM_MEMBER_DISPATCH)
    val substituteVariance = modifiers.has(CLASS_SUBSTITUTE_VARIANCE)
    val changed = mutableSetOf<KCallable<*>>()
    private val implementations = mutableMapOf<KCallable<*>, GeneratedFunction?>()
    val linked get() = implementations.keys
    val annotations = if (jvmDispatch && modifiers.has(CLASS_LINK_MEMBERS)) BridgeLookup(type.java) else null

    fun valueArgument(original: KType, projected: KType): ValueArgument? {
        if (values == null || original.classifier !is KTypeParameter) return null
        val argument = values[projected.classifier as? KClass<*> ?: return null] ?: return null
        return if (!projected.isMarkedNullable || argument.unboxesNullable) argument else null
    }

    fun retain(key: KCallable<*>) {
        implementations[key] = null
    }

    fun record(key: KCallable<*>, source: CallableReference, rebound: GeneratedFunction): Boolean {
        val classMethod = jvmDispatch && (source.owner as? KClass<*>)?.java?.isInterface == false
        if (classMethod && !rebound.isAbstract) implementations[key] = rebound
        else if (key !in implementations) retain(key)
        return classMethod
    }

    fun implementation(method: GeneratedFunction) = implementations[method.reference]
}

context(_: TypeLookup)
private fun MetadataBuilder.mergeParents(
    type: KClass<*>, parents: Array<BoundParent?>, available: Int, modifiers: ClassModifiers,
) {
    val slots = ArrayList<KTypeProjection>()
    for (parameter in typeParameters.orEmpty()) slots.add(KTypeProjection.invariant(Reflection.typeOf(parameter)))
    val child = type.token(slots, false)
    val projection = ParentProjection(type, modifiers, valueArguments)
    keepUnresolved(parents, child, projection)
    var failed = 0
    for (parent in parents) {
        if (parent == null) continue
        val (table, arguments) = parent
        for (fn in table.functions.values) {
            if (!fn.inheritable()) continue
            if (!inherit(table, fn, child, arguments, projection)) failed = failed or fn.group
        }
    }
    // Resolve only after all parent rows have been rebound. A replaced input can
    // collide with a declared overload even when both JVM keys already existed.
    if (projection.changed.isNotEmpty()) mergeOverrides(projection)
    if (failed != 0) restrictMembers(MEMBER_GROUPS and failed.inv())
    val mask = available and failed.inv()
    complete(mask and declaredMembers)
    prune(mask, projection.linked, projection.jvmDispatch)
}

private fun MetadataBuilder.keepUnresolved(
    parents: Array<BoundParent?>, child: KType, projection: ParentProjection,
) {
    val rows = contributors ?: return
    val iterator = rows.iterator()
    while (iterator.hasNext()) {
        val (key, positions) = iterator.next()
        val slot = functions.getValue(key)
        val covered = positions.isNotEmpty() && positions.all { i ->
            parents.getOrNull(i)?.provides(slot, child, typeParameters.orEmpty(), projection) == true
        }
        if (covered) {
            if (slot.hasInheritedBridge || setters[key]?.hasInheritedBridge == true) {
                if (bridges == null) bridges = mutableMapOf()
                bridges!![key] = slot to setters[key]
            }
            iterator.remove()
        } else projection.retain(key)
    }
}

private val GeneratedFunction.group: Int
    get() = if (reference is KProperty<*>) COMPLETE_PROPERTIES else COMPLETE_FUNCTIONS

private fun MetadataBuilder.prune(complete: Int, linked: Set<KCallable<*>>, jvmDispatch: Boolean) {
    val rows = functions.iterator()
    while (rows.hasNext()) {
        val (key, fn) = rows.next()
        if (fn.isDeclared || fn.isConstructor || fn.isStatic || key in linked) continue
        if (complete and fn.group == 0 && !replaced(fn, linked, jvmDispatch)) continue
        rows.remove()
        setters.remove(key)
        annotationTypes?.remove(key)
    }
}

// Single-parent rows have no contributor list. Only a successfully projected and installed
// replacement can retire their old JVM key in an otherwise incomplete group.
private fun MetadataBuilder.replaced(
    slot: GeneratedFunction, linked: Set<KCallable<*>>, jvmDispatch: Boolean,
): Boolean {
    for (fn in functions.values) {
        if (fn.reference !in linked || contributors?.containsKey(fn.reference) == true) continue
        if (slot.matches(fn, typeParameters.orEmpty(), jvmDispatch)) return true
    }
    return false
}

context(_: TypeLookup)
private fun MetadataBuilder.inherit(
    parent: ClassMetadata, source: GeneratedFunction, child: KType, arguments: Map<KTypeParameter, KTypeProjection>,
    projection: ParentProjection,
): Boolean {
    val ref = source.reference as? CallableReference ?: return false
    val setter = parent.setters[ref]
    val token = ref.forOwner(child.classifier as KClass<*>)
    val compiled = functions[token]
    if (compiled?.isDeclared == true || contributors?.containsKey(token) == true) return true
    val key = token.matchingKey(compiled?.reference)
    val frozen = token !in projection.linked && (ref.owner as? KClass<*>)?.java?.isInterface == true
    val rebound = source.inherit(key, child, arguments, projection, compiled.forwardingOwner(child, frozen))
        ?.inheritedObjectMethod(ref, child, projection.jvmDispatch) ?: return false
    // A failed accessor must not turn a frozen bridge into evidence of a replacement.
    val writer = if (setter == null) null else setter.inherit(key, child, arguments, projection,
        setters[key].forwardingOwner(child, frozen)) ?: return false
    val first = if (token in projection.linked) compiled ?: return true else null
    val classMethod = projection.record(token, ref, rebound)
    val jvm = projection.jvmDispatch
    val preferNext = rebound.preferredForKey(first, jvm)
    val selected = first.mergeSameKey(rebound, classMethod, jvm, preferNext)
    // A val and a var can share a getter key. Only the winning property's shape
    // determines whether a writer survives. Never revive a setter from a frozen row.
    val update = when {
        first == null -> writer
        selected.reference !is KMutableProperty<*> -> null
        writer == null -> setters[key]
        else -> setters[key].mergeSameKey(writer, classMethod, jvm, preferNext)
    }
    val markers = when {
        selected.metadata !== rebound.metadata -> annotationTypes?.get(key)
        rebound.metadata === source.metadata -> parent.annotationTypes?.get(ref)
        else -> null
    }
    if (compiled == null || !compiled.overrides(selected, typeParameters.orEmpty())) projection.changed.add(key)
    install(key, selected, update, markers)
    return true
}

// On a class, an interface's abstract redeclaration of an Object method is
// implemented by Object. Full 2.4 still describes the interface declaration.
// Full 2.5 reads annotations from the JVM method and reports the method as open.
private fun GeneratedFunction.inheritedObjectMethod(
    source: CallableReference, child: KType, jvm: Boolean,
): GeneratedFunction {
    val invoke = ObjectMethods.body(source.signature) ?: return this
    if ((source.owner as? KClass<*>)?.java?.isInterface != true) return this
    val owner = (child.classifier as KClass<*>).java
    val flags = if (jvm) (bits and FUNCTION_ABSTRACT.inv()) or FUNCTION_OPEN else bits
    if (owner.isInterface) {
        if (flags == bits) return this
        return GeneratedFunction(reference, signature, flags, metadata, generics, body, slots,
            getterAnnotations, delegate, callerHeaders)
    }
    // A superclass supplies its own row, including inherited Object methods.
    if (owner.superclass != Any::class.java) return this
    val inputs = slots.mapIndexed { i, input ->
        val slot = input as ParameterMetadata
        val modifiers = if (i == 0) slot.bits or PARAMETER_ANY_ERASURE else slot.bits
        ParameterMetadata(i, slot.name, slot.token, modifiers, if (jvm) emptyList() else slot.metadata, reference, false)
    }
    val shape = flags and (FUNCTION_CHECKED_BODY or FUNCTION_PAIR_BODY).inv()
    return GeneratedFunction(reference, signature, shape, if (jvm) emptyList() else metadata, generics,
        invoke, inputs.immutableCopy(), null, null, if (jvm) null else callerHeaders)
}

private fun MetadataBuilder.install(
    key: KCallable<*>, rebound: GeneratedFunction, writer: GeneratedFunction?,
    markers: Map<KClass<out Annotation>, List<String>>?,
) {
    functions[key] = rebound
    if (writer != null) setters[key] = writer else setters.remove(key)
    if (markers != null) {
        if (annotationTypes == null) annotationTypes = mutableMapOf()
        annotationTypes!![key] = markers.toMutableMap()
    } else annotationTypes?.remove(key)
}

context(_: TypeLookup)
private fun MetadataBuilder.mergeOverrides(projection: ParentProjection) {
    // A previous pair can rewrite the surviving row's modality or parameter metadata.
    // Always compare its current value, including the identity check below.
    for (ref in projection.changed) {
        val next = functions[ref] ?: continue
        for (fn in functions.values) {
            if (fn === next || (!fn.isDeclared && fn.reference !in projection.linked)) continue
            if (!fn.overrides(next, typeParameters.orEmpty())) continue
            val key = mergePair(fn, next, projection) ?: continue
            functions.remove(key)
            setters.remove(key)
            annotationTypes?.remove(key)
            break
        }
    }
}

context(_: TypeLookup)
private fun MetadataBuilder.mergePair(
    first: GeneratedFunction, next: GeneratedFunction, projection: ParentProjection,
): KCallable<*>? {
    val hidden = overriddenKey(first, next, projection.linked, projection.jvmDispatch) ?: return null
    if (contributors?.containsKey(first.reference) == true) return next.reference
    if (!first.isDeclared) {
        if (hidden == first.reference) mergeInherited(next, first, projection)
        else mergeInherited(first, next, projection)
    }
    return hidden
}

// A generic bridge in the frozen child retains JVM annotations from its compiler.
// Property annotations belong to the declaration and still follow the installed parent.
private fun MetadataBuilder.mergeInherited(
    winner: GeneratedFunction, other: GeneratedFunction, projection: ParentProjection,
) {
    val jvmDispatch = projection.jvmDispatch
    val key = winner.reference
    val bridge = bridges?.get(key) ?: bridges?.get(other.reference)
    // A private annotation or class literal can require both rows to come from
    // their parents. The missing child row does not make a class method abstract.
    val concrete = projection.implementation(other)
    val implementation = when {
        !jvmDispatch -> other
        key is KProperty<*> -> winner
        bridge != null || concrete != null -> other
        else -> winner
    }
    val reader = if (concrete != null && concrete.suppliesGetterFor(key)) concrete else winner
    val missing = if (concrete != null && winner.isAbstract && bridge == null) projection.annotations else null
    functions[key] = winner.withImplementation(implementation, bridge?.first ?: reader, other, jvmDispatch,
        missing?.find(key))
    val writer = setters[key] ?: return
    val setter = if (jvmDispatch) writer else setters[other.reference] ?: writer
    setters[key] = writer.withImplementation(setter, bridge?.second ?: writer, setter, jvmDispatch,
        missing?.find(key, setter = true))
}

private fun GeneratedFunction.suppliesGetterFor(key: KCallable<*>) =
    key is KProperty<*> && key !is KMutableProperty<*> && reference is KMutableProperty<*>

private fun GeneratedFunction.inheritable(): Boolean =
    !isConstructor && !isStatic && visibility != KVisibility.PRIVATE

// An incomplete table can still contain the exact row. Compare projected parameters
// because covariant JVM return descriptors and generic owner slots can differ.
private fun BoundParent.provides(
    slot: GeneratedFunction, child: KType, owner: List<KTypeParameter>, projection: ParentProjection,
): Boolean {
    val (table, arguments) = this
    if (table.inheritableGroups and slot.group != 0) return true
    for (fn in table.functions.values) {
        if (fn.name != slot.name || !fn.inheritable()) continue
        val key = (fn.reference as? CallableReference)?.forOwner(child.classifier as KClass<*>) ?: continue
        if (key == slot.reference) return true
        val projected = fn.inherit(key, child, arguments, projection) ?: continue
        if (slot.matches(projected, owner, projection.jvmDispatch)) return true
    }
    return false
}

private fun GeneratedFunction.matches(
    other: GeneratedFunction, owner: List<KTypeParameter>, jvmDispatch: Boolean,
): Boolean = overrides(other, owner) && sameMethod(other, jvmDispatch)

private fun GeneratedFunction.sameMethod(other: GeneratedFunction, jvmDispatch: Boolean): Boolean {
    if (!jvmDispatch || reference !is KFunction<*>) return true
    val left = (reference as? CallableReference)?.signature ?: return false
    val right = (other.reference as? CallableReference)?.signature ?: return false
    return left.regionMatches(0, right, 0, left.lastIndexOf('(') + 1)
}

// Full 2.5 also considers JVM method names. Equal projected return types preserve
// supertype order even when the child compiled the JVM key of a later parent.
context(_: TypeLookup)
private fun overriddenKey(
    first: GeneratedFunction, next: GeneratedFunction, linked: Set<KCallable<*>>, jvmDispatch: Boolean,
): KCallable<*>? {
    val a = first.reference
    val b = next.reference
    if (first.isDeclared) return b
    if (!first.sameMethod(next, jvmDispatch)) return null
    // Full 2.4 collapses a cross-module internal namesake into the visible Kotlin slot.
    if (!jvmDispatch && first.visibility != next.visibility) {
        if (first.visibility == KVisibility.PUBLIC) return b
        if (next.visibility == KVisibility.PUBLIC) return a
    }
    if (next.preferredTo(first, jvmDispatch)) return a
    if (!first.preferredTo(next, jvmDispatch)) {
        for (key in linked) {
            if (key == a) break
            if (key == b) return a
        }
    }
    return b
}

// Full 2.4 gives a var precedence over a val. Full 2.5 compares only the
// projected return type and retains the first parent on a tie.
context(_: TypeLookup)
private fun GeneratedFunction.preferredTo(other: GeneratedFunction, jvmDispatch: Boolean): Boolean {
    if (!jvmDispatch && (reference is KMutableProperty<*>) != (other.reference is KMutableProperty<*>))
        return reference is KMutableProperty<*>
    return narrowerThan(other)
}

// JVM signatures include return types. Kotlin overload resolution compares projected inputs.
context(_: TypeLookup)
internal fun GeneratedFunction.narrowerThan(
    other: GeneratedFunction,
): Boolean {
    val offered = signature.arguments.last().type!!
    val current = other.signature.arguments.last().type!!
    if (offered == current) return false
    val first = offered.classifier
    val second = current.classifier
    // A type variable can be narrower than its erased JVM result. Keep the concrete
    // candidate when the other slot has no bound proving greater specificity.
    if (first is KClass<*> && second is KTypeParameter) return resolveSubtype(current, offered) != true
    if (first is KClass<*> && second is KClass<*> && first != second && first != Nothing::class)
        return second.javaObjectType.isAssignableFrom(first.javaObjectType)
    return resolveSubtype(offered, current) == true && resolveSubtype(current, offered) != true
}

// Declare all projected parameters before translating any recursive bounds.
private fun GeneratedFunction.bindMethodParameters(
    key: KCallable<*>, arguments: Map<KTypeParameter, KTypeProjection>,
    bindings: MutableMap<KTypeParameter, KTypeProjection>, substituteVariance: Boolean,
): List<KTypeParameter>? {
    val method = variables.map { old ->
        val current = Reflection.typeParameter(key, old.name, old.variance, old.isReified)
        bindings[old] = KTypeProjection.invariant(Reflection.typeOf(current))
        current
    }
    for (i in method.indices) {
        val old = variables[i].upperBounds
        val bounds = Array(old.size) { old[it].projectMember(bindings, arguments, substituteVariance, true) ?: return null }
        VariableBounds.install(method[i], bounds)
    }
    return method.immutableCopy()
}

// A forwarding method belongs to the frozen child. The installed interface owns its defaults.
private fun GeneratedFunction?.forwardingOwner(child: KType, frozen: Boolean): Class<*>? {
    if (!frozen || this == null) return null
    val owner = (slots.firstOrNull() as? ErasedParameter)?.direct ?: return null
    return owner.takeIf { !it.isInterface && it.kotlin == child.classifier }
}

private fun ParameterMetadata.projected(
    key: KCallable<*>, type: KType, setter: Boolean, unboxes: Boolean, forward: Class<*>?,
): ErasedParameter {
    val original = this as? ErasedParameter
    val erased = if (token != type) erasedClass() else null
    var modifiers = bits
    if (index != 0 && type.hasTypeMarkers()) modifiers = modifiers or PARAMETER_MARKED_TYPE
    if (unboxes) modifiers = modifiers or PARAMETER_UNBOXES_VALUE
    return ErasedParameter(index, name, type, modifiers, metadata, key, setter,
        (if (index == 0) forward else null) ?: original?.direct ?: erased, original?.defaults ?: erased)
}

/** Bind each inherited signature against the concrete parent edge, including type-use markers. */
private fun GeneratedFunction.inherit(
    key: KCallable<*>, child: KType, arguments: Map<KTypeParameter, KTypeProjection>, projection: ParentProjection,
    forward: Class<*>? = null,
): GeneratedFunction? {
    val substituteVariance = projection.substituteVariance
    var method = emptyList<KTypeParameter>()
    val bindings = if (variables.isEmpty()) arguments else HashMap(arguments).apply {
        method = bindMethodParameters(key, arguments, this, substituteVariance) ?: return null
    }
    val inputs = ArrayList<KParameter>(slots.size)
    val types = ArrayList<KTypeProjection>(slots.size + 1)
    var bits = inheritedBits(projection.jvmDispatch)
    var boxes: MutableList<IndexedValue<ValueArgument>>? = null
    for (input in slots) {
        val slot = input as ParameterMetadata
        val type = if (input.index == 0) child
        else slot.token.projectMember(bindings, null, substituteVariance, method.isNotEmpty()) ?: return null
        val value = projection.valueArgument(slot.token, type)
        if (value != null) {
            bits = bits or GeneratedFunction.UNBOXES_VALUES
            if (!type.isMarkedNullable) {
                if (boxes == null) boxes = mutableListOf()
                boxes.add(IndexedValue(input.index, value))
            }
        }
        inputs.add(slot.projected(key, type, isSetter, value != null, forward))
        types.add(KTypeProjection.invariant(type))
    }
    val result = signature.arguments.last().type?.projectMember(bindings, null, substituteVariance, method.isNotEmpty()) ?: return null
    types.add(KTypeProjection.invariant(result))
    val signature = (signature.classifier as KClass<*>).token(types, false)
    if (result.hasTypeMarkers(includeDefinite = true)) bits = bits or FUNCTION_MARKED_RETURN
    var invoke = if (boxes == null) body else {
        bits = bits and FUNCTION_PAIR_BODY.inv()
        ValueArgumentBody(body, boxes)
    }
    if (forward != null) {
        bits = bits and FUNCTION_PAIR_BODY.inv()
        invoke = ForwardingBody(forward, invoke)
    }
    val variables = DescriptorSignature.variables(method, signature, bits, projection.jvmDispatch,
        child.arguments.isNotEmpty(), key is KProperty<*>)
    return GeneratedFunction(key, signature, bits, metadata,
        variables, invoke, inputs.immutableCopy(), getterAnnotations, delegate, callerHeaders)
}

// The JVM descriptor alone loses nullability and nested generic arguments. Full picks the
// narrowest Kotlin declaration before it looks for annotations on the physical JVM method.
// Descriptor lookup treats two mutable declarations as invariant. JVM lookup
// selects the narrower getter. Comparing the Unit results of the two writers
// independently would always retain the first input type.
context(_: TypeLookup)
private fun GeneratedFunction.preferredForKey(previous: GeneratedFunction?, jvmDispatch: Boolean): Boolean {
    if (previous == null) return true
    if (!jvmDispatch && reference is KMutableProperty<*> && previous.reference is KMutableProperty<*>) return false
    return preferredTo(previous, jvmDispatch)
}

private fun GeneratedFunction?.mergeSameKey(
    next: GeneratedFunction, classMethod: Boolean, jvmDispatch: Boolean, preferNext: Boolean,
): GeneratedFunction {
    if (this == null) return next
    val logical = if (preferNext) next else this
    val other = if (logical === next) this else next
    val method = if (!jvmDispatch) logical else if (classMethod) next else this
    val modality = when {
        !jvmDispatch -> other
        logical.reference is KProperty<*> -> logical
        else -> method
    }
    return logical.withImplementation(modality, method, other, jvmDispatch, dispatch = logical.classDispatch(other))
}

private fun GeneratedFunction.classDispatch(other: GeneratedFunction): ClassMethodBody? {
    val receiver = slots.firstOrNull() as? ErasedParameter ?: return null
    if (receiver.direct?.isInterface != true) return null
    val target = other.slots.firstOrNull() as? ErasedParameter ?: return null
    if (target.direct?.isInterface != false) return null
    val owner = (receiver.token.classifier as KClass<*>).java
    return ClassMethodBody(owner, this, other)
}

private fun GeneratedFunction.implementationFlags(
    implementation: GeneratedFunction, other: GeneratedFunction, jvmDispatch: Boolean,
): Int {
    var flags = if (isAbstract && !implementation.isAbstract)
        (bits and FUNCTION_ABSTRACT.inv()) or (implementation.bits and (FUNCTION_OPEN or FUNCTION_FINAL)) else bits
    // In descriptor mode a superclass that merely inherits Object supplies the call
    // body, but the explicit interface redeclaration still makes the method abstract.
    if (!jvmDispatch && isAbstract != other.isAbstract) {
        val concrete = if (isAbstract) other else this
        if ((concrete.slots.firstOrNull() as? ParameterMetadata)?.anyErasure == true)
            flags = (flags and FUNCTION_OPEN.inv()) or FUNCTION_ABSTRACT
    }
    if (reference is KFunction<*>) flags = flags or (other.bits and intersectionMask(jvmDispatch))
    return flags
}

// Choosing an implementation must not read an annotation or enter an enum initializer.
private fun GeneratedFunction.permitsMethodAnnotations() = hasMethodAnnotations ||
    reference is KFunction<*> && (metadata is DeferredAnnotations || !metadata.isNullOrEmpty())

private fun GeneratedFunction.withImplementation(
    implementation: GeneratedFunction, method: GeneratedFunction, other: GeneratedFunction, jvmDispatch: Boolean,
    frozen: BridgeAnnotations? = null, dispatch: ClassMethodBody? = null,
): GeneratedFunction {
    var flags = implementationFlags(implementation, other, jvmDispatch)
    if (dispatch != null) flags = (flags and FUNCTION_PAIR_BODY.inv()) or FUNCTION_CHECKED_BODY
    if (method === this && flags == bits && frozen == null && dispatch == null) return this
    val annotated = permitsMethodAnnotations()
    val physical = if (annotated) method else this
    val stored = if (annotated) frozen?.declaration() else null
    val getter = reference is KProperty<*> && !isSetter
    val inputs = implementationParameters(method, frozen)
    return GeneratedFunction(reference, signature, flags, if (getter) metadata else stored ?: physical.metadata,
        generics, dispatch ?: body, inputs, if (getter) stored ?: physical.getterAnnotations else physical.getterAnnotations,
        delegate, callerHeaders)
}

// Preserve the declaration's projected types and names. The JVM accessor supplies annotations for
// context and extension receivers as well as serialized setter values, independently of method flags.
private fun GeneratedFunction.implementationParameters(next: GeneratedFunction, frozen: BridgeAnnotations?): List<KParameter> {
    if (this === next && frozen == null) return slots
    var copy: ArrayList<KParameter>? = null
    for (i in 1 until slots.size) {
        val slot = slots[i] as ParameterMetadata
        if (slot.name == null && slot.kind == KParameter.Kind.VALUE) continue
        val actual = frozen?.parameter(i) ?: (next.slots[i] as ParameterMetadata).metadata
        if (slot.metadata === actual) continue
        val erased = slot as? ErasedParameter
        if (copy == null) copy = ArrayList(slots)
        copy[i] = ErasedParameter(i, slot.name, slot.token, slot.bits, actual,
            reference, isSetter, erased?.direct, erased?.defaults)
    }
    return if (copy == null) slots else Collections.unmodifiableList(copy)
}

internal fun GeneratedFunction.overrides(parent: GeneratedFunction, owner: List<KTypeParameter>): Boolean {
    if (name != parent.name || (reference is KProperty<*>) != (parent.reference is KProperty<*>)) return false
    if (slots.size != parent.slots.size || isSuspend != parent.isSuspend) return false
    if (variables.size != parent.variables.size) return false
    val binding = if (variables.isEmpty()) emptyMap() else HashMap<KTypeParameter, KTypeProjection>().apply {
        // Both views are already projected onto this owner. Only callable parameters change identity.
        for (parameter in owner) put(parameter, KTypeProjection.invariant(Reflection.typeOf(parameter)))
        for (i in variables.indices) put(parent.variables[i], KTypeProjection.invariant(Reflection.typeOf(variables[i])))
    }
    for (i in variables.indices) {
        val left = variables[i].upperBounds
        val right = parent.variables[i].upperBounds
        if (left.size != right.size) return false
        for (bound in right) if (bound.project(binding) !in left) return false
    }
    return sameInputs(parent, binding)
}

private fun GeneratedFunction.sameInputs(parent: GeneratedFunction, binding: Map<KTypeParameter, KTypeProjection>): Boolean {
    for (index in slots.indices) {
        val own = slots[index] as ParameterMetadata
        val other = parent.slots[index] as ParameterMetadata
        if (own.kind != other.kind) return false
        if (own.type != other.type && own.type != other.type.project(binding)) return false
    }
    return true
}
