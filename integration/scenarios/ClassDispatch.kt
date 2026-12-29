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
}
