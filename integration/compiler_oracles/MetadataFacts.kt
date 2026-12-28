package boundary

import kotlin.reflect.KAnnotatedElement
import kotlin.reflect.KClass
import kotlin.reflect.KMutableProperty1
import kotlin.reflect.KProperty1
import kotlin.reflect.full.declaredMemberFunctions
import kotlin.reflect.full.declaredMemberProperties
import kotlin.reflect.full.findAnnotations
import kotlin.reflect.full.primaryConstructor
import kotlin.reflect.full.superclasses
import kotlin.reflect.jvm.isAccessible

@Target(AnnotationTarget.CLASS, AnnotationTarget.VALUE_PARAMETER, AnnotationTarget.FUNCTION,
    AnnotationTarget.PROPERTY, AnnotationTarget.PROPERTY_GETTER, AnnotationTarget.PROPERTY_SETTER)
annotation class Marker(val key: String)

// A separate owner for each fact prevents one marker from keeping an unrelated fact alive.
@Marker("type") class Catalog
class Scope { class Item }
class Bucket<T : Number>
open class Endpoint
class Client : Endpoint()

class Payload(@param:Marker("constructor") val key: String) {
    @Marker("action") fun save() = key
    fun load(@Marker("argument") name: String = key) = name
    @property:Marker("field") val mapped get() = key
    @get:Marker("read") val readable get() = key
    @set:Marker("write") var writable = key
    @setparam:Marker("input") var sink = key
    val delayed by lazy { key }
}

private fun labels(item: KAnnotatedElement?) =
    item?.findAnnotations<Marker>()?.map { it.key }?.sorted()

private fun sites(type: KClass<*>): String {
    val methods = type.declaredMemberFunctions.associateBy { it.name }
    val properties = type.declaredMemberProperties.associateBy { it.name }
    fun setter(name: String) = (properties[name] as? KMutableProperty1<*, *>)?.setter
    val annotations = listOf(
        labels(type.primaryConstructor?.parameters?.lastOrNull()),
        labels(methods["save"]), labels(methods["load"]?.parameters?.lastOrNull()),
        labels(properties["mapped"]), labels(properties["readable"]?.getter),
        labels(setter("writable")), labels(setter("sink")?.parameters?.lastOrNull()),
    )
    val delayed = properties.getValue("delayed") as KProperty1<Payload, *>
    delayed.isAccessible = true
    val owner = Payload("data")
    val delegate = delayed.getDelegate(owner) as? Lazy<*>
    val cold = delegate?.isInitialized()
    return "$annotations|$cold|${delayed.get(owner)}|${delegate?.isInitialized()}"
}

private fun facts(tagged: KClass<*>, nested: KClass<*>, generic: KClass<*>, derived: KClass<*>): String {
    val classes = nested.nestedClasses.map { it.simpleName }
    val names = generic.typeParameters.map { it.name }
    val parents = derived.superclasses.map { it.simpleName }
    return "${labels(tagged)}|$classes|$names|$parents"
}

fun main() {
    val owners = facts(Catalog::class, Scope::class, Bucket::class, Client::class)
    println("metadata.facts|$owners|${sites(Payload::class)}")
}
