package query
import java.lang.reflect.InvocationTargetException
import literals.*
import kotlin.reflect.KMutableProperty
import kotlin.reflect.KMutableProperty1
import kotlin.reflect.KProperty
import kotlin.reflect.KProperty2
import kotlin.reflect.KCallable
import kotlin.reflect.KVariance
import kotlin.reflect.full.findAnnotations
class Plain : Parent(), Protocol
class Outer : Protocol, Solid()

private fun competing(members: Collection<KCallable<*>>): String {
    val fn = members.single { it.name == "inherited" }
    val prop = members.single { it.name == "status" } as KMutableProperty<*>
    val names = listOf("status", "binaryEdge", "sourceEdge", "setterOnly", "namedEdge", "discard").map { name ->
        (members.single { it.name == name } as KMutableProperty<*>).setter.parameters.last().name
    }
    check(names == listOf("value", "value", null, null, "next", "_")) { names }
    val origin = listOf(fn.annotations, fn.parameters.last().annotations, prop.annotations, prop.getter.annotations,
        prop.setter.annotations, prop.setter.parameters.last().annotations).joinToString("") { annotations ->
        when (val type = annotations.filterIsInstance<Box>().single().nested.single()) {
            Array<Int>::class -> "P"
            Array<Array<Visible>>::class -> "S"
            else -> error("Lost literal dimensions for $type")
        }
    }
    fun List<Annotation>.edge() = filterIsInstance<Edge>().singleOrNull()?.owner ?: "-"
    val edges = listOf("abstractOnly", "concreteOnly").joinToString(" ") { name ->
        val target = members.single { it.name == name }
        target.annotations.edge() + "/" + target.parameters.last().annotations.edge()
    }
    val accessors = listOf("setterEdge", "parameterEdge").joinToString(" ") { name ->
        val target = members.single { it.name == name } as KMutableProperty<*>
        val setter = target.setter
        listOf(target.getter.annotations, setter.annotations, setter.parameters.last().annotations)
            .joinToString("/") { it.edge() }
    }
    val properties = listOf("selected", "unmarked", "binaryRead", "contractOnly").joinToString(" ") { name ->
        val target = members.single { it.name == name } as KProperty<*>
        val kind = if (target is KMutableProperty<*>) "var" else "val"
        "$kind:${target.annotations.edge()}/${target.getter.annotations.edge()}"
    }
    return "$origin $edges $accessors $properties"
}
class Other : Contract<CharSequence> {
    var writes = 0
    override var marker = 99
        set(value) { writes++; field = value }
    override val String.label get() = length + 1
    override val Int.label get() = this + 1
    override fun convert(value: CharSequence) = 73
}

private fun outcome(block: () -> Any?) = try {
    block().toString()
} catch (_: IllegalArgumentException) {
    "wrong"
} catch (_: NullPointerException) {
    "null"
} catch (error: InvocationTargetException) {
    check(error.cause is ClassCastException)
    "cast"
}

private fun receivers(contract: List<KCallable<*>>, members: Collection<KCallable<*>>): String {
    val method = members.single { it.name == "convert" }
    val p = contract[0] as KMutableProperty1<Any?, Int>
    val q = contract[1] as KProperty2<Any?, String, *>
    fun invoke(x: Any?) = listOf(
        outcome { p.get(x) }, outcome { p.call(x) }, outcome { p.getter.call(x) },
        outcome { q.get(x, "abc") }, outcome { q.call(x, "abc") }, outcome { q.getter.call(x, "abc") },
        outcome { method.call(x, "abc") },
        outcome { p.set(x, 42) }, outcome { p.setter.call(x, 42) },
    )
    val base = listOf("0", "0", "0", "3", "3", "3", "0", "kotlin.Unit", "kotlin.Unit")
    check(invoke(Plain()) == base && invoke(Parent()) == base)
    check(invoke(Any()) == List(base.size) { "wrong" })
    check(invoke(null) == List(base.size) { "null" })
    // The Object bridge owns the generic cast. It is not a pre-call argument error.
    val generic = members.single { it.name == "generic" } as KMutableProperty1<Any?, Any?>
    val owner = Parent()
    val other = Other()
    return (invoke(other) + listOf(other.marker, other.writes,
        outcome { method.call(owner, 9) }, outcome { generic.set(owner, 9) }, outcome { generic.setter.call(owner, 9) },
    )).joinToString()
}

fun binaryArguments(): String {
    val members = Plain::class.members
    val method = members.single { it.name == "tagged" && it.parameters.size == 3 }
    val ref = method.annotations.filterIsInstance<Ref>().single()
    fun List<Annotation>.box() = filterIsInstance<Box>().single().nested.single().java.name
    val property = members.single { it.name == "message" } as KProperty<*>
    val single = members.single { it.name == "tagged" && it.parameters.size == 2 &&
        it.parameters.last().type.classifier == String::class }
    val bridge = members.single { it.name == "bridge" }
    val contract = listOf(members.single { it.name == "marker" }) +
        listOf(String::class, Int::class).map { receiver ->
            members.single { it.name == "label" && it.parameters.last().type.classifier == receiver }
        }
    val routes = members.filter { it.name == "route" }.sortedBy { it.parameters.last().name }
    val payloads = members.filter { it.name == "payload" }.map { it as KMutableProperty<*> }
        .sortedBy { it.parameters.last().type.arguments.single().variance != KVariance.IN }
    val names = listOf(ref.kind.java.name, ref.other.nested.single().java.name) +
        ref.values.map { it.java.name } + method.parameters.drop(1).map { it.annotations.box() } +
        members.filter { it.name == "tagged" && it.parameters.size == 2 }
            .sortedBy {
                val type = it.parameters.last().type
                when (type.classifier) {
                    Int::class -> if (type.isMarkedNullable) 2 else 1
                    String::class -> 3
                    else -> 4
                }
            }
            .map { it.annotations.box() } +
        members.single { it.name == "convert" }.annotations.box() +
        single.findAnnotations<Mark>().map { it.target.java.name } +
        members.single { it.name == "annotated" }.annotations.box() +
        (members.single { it.name == "annotated" } as KProperty<*>).getter.annotations.box() +
        property.annotations.box() + property.getter.annotations.box() +
        bridge.parameters.drop(1).map { it.annotations.box() } +
        listOf("input", "text").flatMap { name ->
            val fn = members.single { it.name == name }
            listOf(fn.annotations.box(), fn.parameters.last().annotations.box())
        } + listOf("join", "raw", "boxed").map { name -> members.single { it.name == name }.annotations.box() } +
        routes.map { it.annotations.box() } +
        payloads.flatMap {
            listOf(it.annotations.box(), it.getter.annotations.box(), it.setter.annotations.box(),
                it.setter.parameters.last().annotations.box())
        } + contract.flatMap { listOf(it.annotations.box(), (it as KProperty<*>).getter.annotations.box()) }
    val poll = listOf("ready", "done").flatMap { name ->
        val fn = members.single { it.name == name }
        listOf(fn.annotations.box(), fn.parameters.last().annotations.box(), fn.call(Plain(), 7).toString())
    }
    return (names + poll).joinToString() + " / " + receivers(contract, members) +
        " / " + competing(members) + " / " + competing(Outer::class.members)
}
