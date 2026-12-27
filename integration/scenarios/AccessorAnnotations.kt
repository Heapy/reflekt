package cases

import kotlin.reflect.*
import kotlin.reflect.full.*

@Retention(AnnotationRetention.RUNTIME)
@Target(AnnotationTarget.PROPERTY, AnnotationTarget.PROPERTY_GETTER, AnnotationTarget.PROPERTY_SETTER,
    AnnotationTarget.VALUE_PARAMETER)
annotation class Site(val value: String)

@property:Site("top")
@get:Site("readTop")
@set:Site("writeTop")
@setparam:Site("newTop")
var annotatedTop = 1

class Sites {
    @property:Site("member")
    @get:Site("readMember")
    @set:Site("writeMember")
    @setparam:Site("newMember")
    var label = "value"

    @property:Site("extension")
    @get:Site("readExtension")
    @set:Site("writeExtension")
    var String.note: String
        get() = this + label
        set(value) { label = value }

    @get:Site("onlyGetter")
    val computed get() = label.length
}

private fun labels(vararg elements: KAnnotatedElement) = elements.map { source ->
    source.findAnnotations<Site>().map { it.value }
}

fun accessorAnnotations(type: KClass<Sites>) {
    val top = ::annotatedTop
    val p = Sites::label
    val viaIndex = type.memberProperties.single { it.name == "label" } as KMutableProperty1<*, *>
    val bound = Sites()::label
    val extension = type.memberExtensionProperties.single() as KMutableProperty2<*, *, *>
    val readOnly = Sites::computed
    println("case annotationSites " + listOf(
        labels(top, top.getter, top.setter, top.setter.parameters.last()),
        labels(p, p.getter, p.setter, p.setter.parameters.last()),
        labels(viaIndex, viaIndex.getter, viaIndex.setter),
        labels(bound, bound.getter, bound.setter),
        labels(extension, extension.getter, extension.setter),
        labels(readOnly, readOnly.getter),
        p.getter.findAnnotation<Site>()?.value, p.setter.annotations.filterIsInstance<Site>().map { it.value },
    ))
}
