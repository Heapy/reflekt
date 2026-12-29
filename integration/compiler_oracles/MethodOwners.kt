package boundary

import kotlin.reflect.*

class InterfaceFirst : Protocol, Service()
class ClassFirst : Service(), Protocol
abstract class AbstractReceiver : Protocol
class Explicit : Service(), Protocol {
    @Label("local") override fun submit(@Label("local-value") text: String) = text.reversed()
    override var topic: String = ""
        set(next) { field = next }
}

private fun List<Annotation>.labels() = filterIsInstance<Label>().joinToString("+") { it.value }.ifEmpty { "-" }
private fun KType.name() = (this.classifier as KClass<*>).simpleName

private fun snapshot(members: Collection<KCallable<*>>): List<String> {
    val methods = members.filterIsInstance<KFunction<*>>().filter { it.name == "submit" || it.name == "route" }
        .sortedBy { it.name + it.parameters.last().type.name() }
    val fields = members.filterIsInstance<KMutableProperty<*>>().sortedBy { it.name }
    val arguments = methods.map { it.parameters.last() }
    val setters = fields.map { it.setter.parameters.last() }
    val accessors = fields.map { it.getter } + fields.map { it.setter }
    return listOf(
        (methods + fields).joinToString(",") { it.name + ":" + it.returnType.name() },
        (arguments + setters).joinToString(",") { it.name + ":" + it.kind + ":" + it.type.name() },
        (methods + fields + accessors).joinToString(",") {
            (if (it.isAbstract) "A" else "") + (if (it.isOpen) "O" else "") + (if (it.isFinal) "F" else "")
        },
        methods.joinToString(",") { it.annotations.labels() },
        arguments.joinToString(",") { it.annotations.labels() },
        fields.joinToString(",") { it.annotations.labels() },
        fields.joinToString(",") { it.getter.annotations.labels() },
        fields.joinToString(",") { it.setter.annotations.labels() },
        setters.joinToString(",") { it.annotations.labels() },
    )
}

fun published() = listOf(InterfaceFirst::class, ClassFirst::class, AbstractReceiver::class, Explicit::class).map {
    it.simpleName to snapshot(it.members)
}

interface View {
    @Label("view") @get:Label("view") val title: String
    val plain: String
}

open class Store {
    @Label("store") @get:Label("read") open var title = "title"
    @Label("store") @get:Label("read") open var plain = "plain"
}

open class ViewFirst : View, Store()
class Relay : ViewFirst()
class StoreFirst : Store(), View

fun propertyOrigins() = views().joinToString(";") { type ->
    val members = type.members
    listOf("title", "plain").joinToString(",") { name ->
        val property = members.single { it.name == name } as KProperty<*>
        val kind = if (property is KMutableProperty<*>) "var" else "val"
        "$kind:${property.annotations.labels()}/${property.getter.annotations.labels()}"
    }
}

class BridgeView : Projection<String>, Store()
private fun views() = listOf(ViewFirst::class, Relay::class, StoreFirst::class, BridgeView::class)

abstract class Deferred : Protocol, AbstractService()
abstract class Indirect : Deferred()

fun abstractOrigins() = listOf(Deferred::class, Indirect::class).joinToString(";") {
    snapshot(it.members).drop(3).joinToString("/")
}
