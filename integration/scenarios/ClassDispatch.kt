package cases

import kotlin.jvm.internal.ClassBasedDeclarationContainer
import kotlin.reflect.*
import kotlin.reflect.full.*

class MirrorOwner(val value: String) {
    constructor() : this("unused")
    fun read() = value
    fun read(fallback: String) = value.ifEmpty { fallback }
}

private class Mirror : KClass<MirrorOwner> by MirrorOwner::class, ClassBasedDeclarationContainer {
    override fun hashCode(): Int = error("Unexpected hash")
    override val jClass: Class<*> get() = error("Unexpected class lookup")
    override val isFinal = false
    override val isData = true
    override val annotations = listOf(Label(8), Label(3))
    override val visibility: KVisibility get() = error("custom visibility")
    val calls = mutableListOf<String>()
    private val reader: KFunction1<MirrorOwner, String> = MirrorOwner::read
    private val factory: KFunction1<String, MirrorOwner> = ::MirrorOwner
    override val members get() = listOf(reader).also { calls += "members" }
    override val constructors get() = listOf(factory).also { calls += "constructors" }
}

// Keep the receiver statically typed as KClass so both ordinary and fused lowerings see it.
private fun observations(type: KClass<MirrorOwner>) = listOf(
    type.isFinal, type.isData, type.findAnnotation<Label>()?.number,
    type.findAnnotations<Label>().map { it.number },
    type.members.single { it.name == "read" }.name,
    type.members.single { it.name == "read" }.call(MirrorOwner("member")),
    type.constructors.single().call("created").value,
    runCatching { type.visibility }.exceptionOrNull()?.message,
)

fun compareClassDispatch() {
    val type = Mirror()
    println("case custom-class ${observations(type)} ${type.calls}")
    val parents = ParentView()
    println("case custom-parents ${relationships(parents)} ${parents.calls}")
    parents.calls.clear()
    val classifiers = listOf(parents, String::class, FactoryRoot::class.typeParameters.single())
    println("case custom-arity ${classifiers.map(::rejectExtraArgument)} ${parents.calls}")
    val view = FactoryView()
    println("case custom-extensions ${extensions(view)} ${view.calls}")
    view.calls.clear()
    println("case custom-hierarchy ${hierarchy(view)} ${view.calls}")
}

private fun rejectExtraArgument(classifier: KClassifier): String {
    val annotations = object : AbstractList<Annotation>() {
        override val size get(): Int = error("Unexpected annotation size")
        override fun get(index: Int): Annotation = error("Unexpected annotation")
    }
    val failure = runCatching { classifier.createType(listOf(KTypeProjection.STAR), annotations = annotations) }
        .exceptionOrNull()
    check(failure is IllegalArgumentException)
    check(failure.message == "Class declares 0 type parameters, but 1 were provided.")
    return failure.javaClass.simpleName
}

private class ParentView : KClass<MirrorOwner> by MirrorOwner::class, ClassBasedDeclarationContainer {
    val calls = mutableListOf<String>()
    override val jClass: Class<*> get() = error("Unexpected class lookup")
    override val supertypes get() = listOf(typeOf<String>()).also { calls += "parents" }
    override val typeParameters get() = emptyList<KTypeParameter>().also { calls += "parameters" }
}

private fun relationships(type: KClass<*>): List<Any?> {
    val token = type.createType(nullable = true)
    return listOf(
        token.classifier === type, token.isMarkedNullable, token.arguments.size,
        type.starProjectedType.classifier === type, type.superclasses.map { it.simpleName },
        type.isSubclassOf(type), type.isSubclassOf(CharSequence::class),
        Number::class.isSuperclassOf(type), String::class.isSubclassOf(type),
    )
}

open class FactoryRoot<T>
open class FactoryStep<T> : FactoryRoot<List<T>>()
class FactoryOwner(val label: String = "default") : FactoryStep<String>() {
    fun read() = label
    companion object Selected
}

private class FactoryView : KClass<FactoryOwner> by FactoryOwner::class, ClassBasedDeclarationContainer {
    val calls = mutableListOf<String>()
    override val jClass: Class<*> get() = error("Unexpected class lookup")
    override val members get() = listOf<KCallable<*>>(FactoryOwner::read, FactoryOwner::label, FactoryOwner::read)
        .also { calls += "members" }
    override val constructors get() = listOf(::FactoryOwner).also { calls += "constructors" }
    override val nestedClasses get() = listOf(String::class, FactoryOwner::class, FactoryOwner.Selected::class)
        .also { calls += "nested" }
    override val supertypes get() = listOf(typeOf<FactoryOwner>(), typeOf<FactoryStep<String>>())
        .also { calls += "parents" }
}

private fun extensions(type: KClass<FactoryOwner>) = listOf(
    type.functions.map { it.name },
    type.createInstance().label,
    type.companionObject == FactoryOwner.Selected::class,
    type.companionObjectInstance === FactoryOwner.Selected,
)

private fun hierarchy(type: KClass<*>) = listOf(
    type.allSuperclasses.map { it.simpleName },
    type.allSupertypes.single { it.classifier == FactoryRoot::class }
        .arguments.single().type == typeOf<List<String>>(),
)
