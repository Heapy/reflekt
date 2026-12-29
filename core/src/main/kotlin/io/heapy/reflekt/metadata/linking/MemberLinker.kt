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
    if (resolved) mergeParents(type, parents, mask, modifiers.has(CLASS_JVM_MEMBER_DISPATCH))
}

context(_: TypeLookup)
private fun MetadataBuilder.mergeParents(
    type: KClass<*>, parents: Array<BoundParent?>, available: Int, jvmDispatch: Boolean,
) {
    val slots = ArrayList<KTypeProjection>()
    for (parameter in typeParameters.orEmpty()) slots.add(KTypeProjection.invariant(Reflection.typeOf(parameter)))
    val child = type.token(slots, false)
    // Rebinding gives every reference the child as its owner. Retain class versus
    // interface origin until projected signatures and different JVM keys are merged.
    val linked = mutableMapOf<KCallable<*>, Boolean>()
    keepUnresolved(parents, child, linked, jvmDispatch)
    var failed = 0
    val changed = mutableSetOf<KCallable<*>>()
    for (parent in parents) {
        if (parent == null) continue
        val (table, arguments) = parent
        for (fn in table.functions.values) {
            if (!fn.inheritable()) continue
            if (!inherit(table, fn, child, arguments, linked, changed, jvmDispatch)) failed = failed or fn.group
        }
    }
    // Resolve only after all parent rows have been rebound. A replaced input can
    // collide with a declared overload even when both JVM keys already existed.
    if (changed.isNotEmpty()) mergeOverrides(changed, linked, jvmDispatch)
    if (failed != 0) restrictMembers(MEMBER_GROUPS and failed.inv())
    val mask = available and failed.inv()
    complete(mask and declaredMembers)
    prune(mask, linked.keys, jvmDispatch)
}

private fun MetadataBuilder.keepUnresolved(
    parents: Array<BoundParent?>, child: KType, linked: MutableMap<KCallable<*>, Boolean>, jvmDispatch: Boolean,
) {
    val rows = contributors ?: return
    val iterator = rows.iterator()
    while (iterator.hasNext()) {
        val (key, positions) = iterator.next()
        val slot = functions.getValue(key)
        val covered = positions.isNotEmpty() && positions.all { i ->
            parents.getOrNull(i)?.provides(slot, child, typeParameters.orEmpty(), jvmDispatch) == true
        }
        if (covered) {
            if (slot.hasInheritedBridge || setters[key]?.hasInheritedBridge == true) {
                if (bridges == null) bridges = mutableMapOf()
                bridges!![key] = slot to setters[key]
            }
            iterator.remove()
        } else linked[key] = false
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
    linked: MutableMap<KCallable<*>, Boolean>, changed: MutableSet<KCallable<*>>, jvmDispatch: Boolean,
): Boolean {
    val ref = source.reference as? CallableReference ?: return false
    val setter = parent.setters[ref]
    val token = ref.forOwner(child.classifier as KClass<*>)
    val compiled = functions[token]
    if (compiled?.isDeclared == true || contributors?.containsKey(token) == true) return true
    val key = token.matchingKey(compiled?.reference)
    val rebound = source.inherit(key, child, arguments, source.metadata) ?: return false
    // A failed accessor must not turn a frozen bridge into evidence of a replacement.
    val writer = if (setter == null) null else setter.inherit(key, child, arguments, setter.metadata) ?: return false
    val first = if (token in linked) compiled ?: return true else null
    val classMethod = jvmDispatch && (ref.owner as? KClass<*>)?.java?.isInterface == false
    if (first == null || classMethod) linked[token] = classMethod
    val selected = first.mergeSameKey(rebound, classMethod, jvmDispatch)
    // A val and a var can share a getter key. Only the winning property's shape
    // determines whether a writer survives. Never revive a setter from a frozen row.
    val update = when {
        first == null -> writer
        selected.reference !is KMutableProperty<*> -> null
        writer == null -> setters[key]
        else -> setters[key].mergeSameKey(writer, classMethod, jvmDispatch)
    }
    val markers = if (selected.metadata === rebound.metadata) parent.annotationTypes?.get(ref) else annotationTypes?.get(key)
    if (compiled == null || !compiled.overrides(selected, typeParameters.orEmpty())) changed.add(key)
    install(key, selected, update, markers)
    return true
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
private fun MetadataBuilder.mergeOverrides(
    changed: Set<KCallable<*>>, linked: Map<KCallable<*>, Boolean>, jvmDispatch: Boolean,
) {
    // A previous pair can rewrite the surviving row's modality or parameter metadata.
    // Always compare its current value, including the identity check below.
    for (ref in changed) {
        val next = functions[ref] ?: continue
        for (fn in functions.values) {
            if (fn === next || (!fn.isDeclared && fn.reference !in linked)) continue
            if (!fn.overrides(next, typeParameters.orEmpty())) continue
            val key = mergePair(fn, next, linked, jvmDispatch) ?: continue
            functions.remove(key)
            setters.remove(key)
            annotationTypes?.remove(key)
            break
        }
    }
}

context(_: TypeLookup)
private fun MetadataBuilder.mergePair(
    first: GeneratedFunction, next: GeneratedFunction, linked: Map<KCallable<*>, Boolean>, jvmDispatch: Boolean,
): KCallable<*>? {
    val hidden = overriddenKey(first, next, linked.keys, jvmDispatch) ?: return null
    if (contributors?.containsKey(first.reference) == true) return next.reference
    if (!first.isDeclared) {
        val classMethod = linked[hidden] == true
        if (hidden == first.reference) mergeInherited(next, first, jvmDispatch, classMethod)
        else mergeInherited(first, next, jvmDispatch, classMethod)
    }
    return hidden
}

// A generic bridge in the frozen child retains JVM annotations from its compiler.
// Property annotations belong to the declaration and still follow the installed parent.
private fun MetadataBuilder.mergeInherited(
    winner: GeneratedFunction, other: GeneratedFunction, jvmDispatch: Boolean, classMethod: Boolean,
) {
    val key = winner.reference
    val bridge = bridges?.get(key) ?: bridges?.get(other.reference)
    // A private annotation or class literal can require both rows to come from
    // their parents. The missing child row does not make a class method abstract.
    val implemented = classMethod && !other.isAbstract
    val implementation = when {
        !jvmDispatch -> other
        key is KProperty<*> -> winner
        bridge != null || implemented -> other
        else -> winner
    }
    val mutableReader = implemented && key is KProperty<*> && key !is KMutableProperty<*> &&
        other.reference is KMutableProperty<*>
    val reader = if (mutableReader) other else winner
    functions[key] = winner.withImplementation(implementation, bridge?.first ?: reader, other, jvmDispatch)
    val writer = setters[key] ?: return
    val setter = if (jvmDispatch) writer else setters[other.reference] ?: writer
    setters[key] = writer.withImplementation(setter, bridge?.second ?: writer, setter, jvmDispatch)
}

private fun GeneratedFunction.inheritable(): Boolean =
    !isConstructor && !isStatic && visibility != KVisibility.PRIVATE

// An incomplete table can still contain the exact row. Compare projected parameters
// because covariant JVM return descriptors and generic owner slots can differ.
private fun BoundParent.provides(
    slot: GeneratedFunction, child: KType, owner: List<KTypeParameter>, jvmDispatch: Boolean,
): Boolean {
    val (table, arguments) = this
    if (table.inheritableGroups and slot.group != 0) return true
    for (fn in table.functions.values) {
        if (fn.name != slot.name || !fn.inheritable()) continue
        val key = (fn.reference as? CallableReference)?.forOwner(child.classifier as KClass<*>) ?: continue
        if (key == slot.reference) return true
        val projected = fn.inherit(key, child, arguments, fn.metadata) ?: continue
        if (slot.matches(projected, owner, jvmDispatch)) return true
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

// The JVM method supplies parameter annotations independently of the declaration's method flag.
private fun GeneratedFunction.permitsMethodAnnotations() = hasMethodAnnotations || !metadata.isNullOrEmpty()

/** Bind each inherited signature against the concrete parent edge, including type-use markers. */
private fun GeneratedFunction.inherit(
    key: KCallable<*>, child: KType, arguments: Map<KTypeParameter, KTypeProjection>, annotations: List<Annotation>?,
): GeneratedFunction? {
    var method = emptyList<KTypeParameter>()
    val bindings = if (typeParameters.isEmpty()) arguments else HashMap(arguments).apply {
        val currentParameters = ArrayList<KTypeParameter>(typeParameters.size)
        // Declare every projected parameter before translating any recursive bounds.
        for (old in typeParameters) {
            val current = Reflection.typeParameter(key, old.name, old.variance, old.isReified)
            currentParameters.add(current)
            put(old, KTypeProjection.invariant(Reflection.typeOf(current)))
        }
        for (i in currentParameters.indices) {
            val old = typeParameters[i].upperBounds
            val bounds = Array(old.size) { old[it].project(this, arguments) ?: return null }
            Reflection.setUpperBounds(currentParameters[i], *bounds)
        }
        method = currentParameters.immutableCopy()
    }
    val inputs = ArrayList<KParameter>(parameters.size)
    val types = ArrayList<KTypeProjection>(parameters.size + 1)
    for (input in parameters) {
        val slot = input as ParameterMetadata
        val type = if (input.index == 0) child else slot.token.project(bindings) ?: return null
        val erased = if (slot.token != type) slot.erasedClass() else null
        val modifiers = if (input.index != 0 && type.hasReceiverType())
            slot.bits or PARAMETER_MARKED_TYPE else slot.bits
        val original = input as? ErasedParameter
        inputs.add(ErasedParameter(slot.index, slot.name, type, modifiers, slot.metadata, key, isSetter,
            original?.direct ?: erased, original?.defaults ?: erased))
        types.add(KTypeProjection.invariant(type))
    }
    val result = signature.arguments.last().type?.project(bindings) ?: return null
    types.add(KTypeProjection.invariant(result))
    val signature = (signature.classifier as KClass<*>).token(types, false)
    val inherited = bits and FUNCTION_DECLARED.inv()
    val bits = if (result.hasReceiverType()) inherited or FUNCTION_MARKED_RETURN else inherited
    return GeneratedFunction(key, signature, bits, annotations,
        method, body, inputs.immutableCopy(), getterAnnotations, delegate)
}

// The JVM descriptor alone loses nullability and nested generic arguments. Full picks the
// narrowest Kotlin declaration before it looks for annotations on the physical JVM method.
context(_: TypeLookup)
private fun GeneratedFunction?.mergeSameKey(
    next: GeneratedFunction, classMethod: Boolean, jvmDispatch: Boolean,
): GeneratedFunction {
    if (this == null) return next
    val logical = if (next.preferredTo(this, jvmDispatch)) next else this
    val other = if (logical === next) this else next
    if (!jvmDispatch) return logical.withImplementation(other, logical, other, false)
    val method = if (classMethod) next else this
    val modality = if (logical.reference is KProperty<*>) logical else method
    return logical.withImplementation(modality, method, other, true)
}

private fun GeneratedFunction.withImplementation(
    implementation: GeneratedFunction, method: GeneratedFunction, other: GeneratedFunction, jvmDispatch: Boolean,
): GeneratedFunction {
    var flags = if (isAbstract && !implementation.isAbstract)
        (bits and FUNCTION_ABSTRACT.inv()) or (implementation.bits and (FUNCTION_OPEN or FUNCTION_FINAL)) else bits
    if (reference is KFunction<*>) flags = flags or (other.bits and intersectionMask(jvmDispatch))
    if (method === this && flags == bits) return this
    val physical = if (hasMethodAnnotations || reference is KFunction<*> && permitsMethodAnnotations()) method else this
    val slots = if (method === this) parameters else implementationParameters(method)
    return GeneratedFunction(reference, signature, flags, if (reference is KFunction<*> || isSetter) physical.metadata else metadata,
        typeParameters, body, slots, physical.getterAnnotations, delegate)
}

// Preserve the declaration's projected types and names. The JVM accessor supplies annotations for
// context and extension receivers as well as serialized setter values, independently of method flags.
private fun GeneratedFunction.implementationParameters(next: GeneratedFunction): List<KParameter> {
    var copy: ArrayList<KParameter>? = null
    for (i in 1 until parameters.size) {
        val slot = parameters[i] as ParameterMetadata
        if (slot.name == null && slot.kind == KParameter.Kind.VALUE) continue
        val actual = (next.parameters[i] as ParameterMetadata).metadata
        if (slot.metadata === actual) continue
        val erased = slot as? ErasedParameter
        if (copy == null) copy = ArrayList(parameters)
        copy[i] = ErasedParameter(i, slot.name, slot.token, slot.bits, actual,
            reference, isSetter, erased?.direct, erased?.defaults)
    }
    return if (copy == null) parameters else Collections.unmodifiableList(copy)
}

internal fun GeneratedFunction.overrides(parent: GeneratedFunction, owner: List<KTypeParameter>): Boolean {
    if (name != parent.name || (reference is KProperty<*>) != (parent.reference is KProperty<*>)) return false
    if (parameters.size != parent.parameters.size || isSuspend != parent.isSuspend) return false
    if (typeParameters.size != parent.typeParameters.size) return false
    val binding = if (typeParameters.isEmpty()) emptyMap() else HashMap<KTypeParameter, KTypeProjection>().apply {
        // Both views are already projected onto this owner. Only callable parameters change identity.
        for (parameter in owner) put(parameter, KTypeProjection.invariant(Reflection.typeOf(parameter)))
        for (i in typeParameters.indices) put(parent.typeParameters[i], KTypeProjection.invariant(Reflection.typeOf(typeParameters[i])))
    }
    for (i in typeParameters.indices) {
        val left = typeParameters[i].upperBounds
        val right = parent.typeParameters[i].upperBounds
        if (left.size != right.size) return false
        for (bound in right) if (bound.project(binding) !in left) return false
    }
    return sameInputs(parent, binding)
}

private fun GeneratedFunction.sameInputs(parent: GeneratedFunction, binding: Map<KTypeParameter, KTypeProjection>): Boolean {
    for (index in parameters.indices) {
        val own = parameters[index] as ParameterMetadata
        val other = parent.parameters[index] as ParameterMetadata
        if (own.kind != other.kind) return false
        if (own.type != other.type && own.type != other.type.project(binding)) return false
    }
    return true
}
