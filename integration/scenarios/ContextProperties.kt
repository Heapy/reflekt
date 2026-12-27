@file:OptIn(ExperimentalContextParameters::class)

package cases

import kotlin.reflect.*
import kotlin.reflect.full.*
import kotlin.reflect.jvm.isAccessible

@Target(AnnotationTarget.PROPERTY, AnnotationTarget.PROPERTY_GETTER, AnnotationTarget.PROPERTY_SETTER)
annotation class PropertySite(val name: String)

class PropertyContexts {
    val ordinary get() = 0

    context(code: Int)
    @property:PropertySite("property")
    @get:PropertySite("getter")
    @set:PropertySite("setter")
    private var secret: String
        get() = description + code
        set(value) { description = value + code }

    context(code: Int)
    private var String.privateExtension: String
        get() = this + description + code
        set(value) { description = this + value + code }

    val String.normalExtension get() = length
    var description = "-"
    var writes = 0

    context(@ContextTag("key") who: String, code: Int)
    val many get() = who + code

    context(code: Int)
    var selected: String
        get() = description + code
        set(newValue) { writes++; description = newValue + code }

    context(_: CharSequence, code: Int)
    var String.decorated: String
        get() = this + code
        set(text) { writes++; description = this + text + code }

    context(`$context-message`: String)
    @get:JvmName("contextName")
    val quotedProperty get() = `$context-message`
}

fun compareContextProperties(type: KClass<PropertyContexts>) {
    compareContextAccess(type)
    val owner = PropertyContexts()
    val members = type.members.associateBy { it.name }
    val declared = type.declaredMembers.map { it.name }
    println("case context-property filters " + listOf(
        type.memberProperties.map { it.name }.sorted(), type.declaredMemberProperties.map { it.name }.sorted(),
        type.memberExtensionProperties.map { it.name }.sorted(), type.declaredMemberExtensionProperties.map { it.name }.sorted(),
        PropertyContexts::class.memberProperties.map { it.name }.sorted(),
        PropertyContexts::class.memberExtensionProperties.map { it.name }.sorted(),
    ))
    fun args(fn: KCallable<*>) = fn.parameters.associateWith {
        when (it.kind) {
            KParameter.Kind.INSTANCE -> owner
            KParameter.Kind.CONTEXT -> if (it.name == "code") 11 else "key"
            KParameter.Kind.EXTENSION_RECEIVER -> "ext"
            KParameter.Kind.VALUE -> "set"
        }
    }
    fun failure(block: () -> Any?) = runCatching(block).exceptionOrNull()?.javaClass?.simpleName
    fun compareKeys(property: KProperty<*>, getter: KProperty.Getter<*>, again: KProperty.Getter<*>) {
        val own = args(property)
        val read = args(getter)
        println("case property-keys ${property.name} ${own.size} " + listOf(
            getter == again, getter.hashCode() == property.hashCode(),
            property.parameters == getter.parameters, getter.parameters == again.parameters,
            getter.parameters.map { it.index }, property.callBy(own), again.callBy(read),
            failure { getter.callBy(own) }, failure { property.callBy(read) },
        ))
    }
    val ordinary = PropertyContexts::ordinary
    compareKeys(ordinary, ordinary.getter, PropertyContexts::ordinary.getter)
    val bound = owner::ordinary
    compareKeys(bound, bound.getter, owner::ordinary.getter)
    val extension = members.getValue("normalExtension") as KProperty2<*, *, *>
    compareKeys(extension, extension.getter, extension.getter)
    val hidden = members.getValue("secret") as KMutableProperty<*>
    val handles = listOf(hidden, hidden.getter, hidden.setter)
    val denied = failure { hidden.call(owner, 5) }
    hidden.getter.isAccessible = true
    val readAccess = handles.map { it.isAccessible }
    val readHidden = hidden.getter.call(owner, 5)
    val deniedWrite = failure { hidden.setter.call(owner, 4, "skip") }
    hidden.isAccessible = true
    compareKeys(hidden, hidden.getter, hidden.getter)
    hidden.setter.call(owner, 4, "set")
    hidden.isAccessible = false
    val revoked = failure { hidden.getter.call(owner, 5) }
    println("context-property denied " + listOf(denied, deniedWrite, revoked))
    println("case context-property access " + listOf(
        handles.map { it.findAnnotation<PropertySite>()?.name }, readAccess, readHidden,
        owner.description, handles.map { it.isAccessible },
    ))
    for (name in listOf("many", "selected", "decorated", "quotedProperty")) {
        check(name in declared)
        val property = members.getValue(name) as KProperty<*>
        val read = property.getter
        compareKeys(property, read, property.getter)
        val inputs = args(property)
        val positional = inputs.values.toTypedArray()
        println("case context-property $name " + listOf(
            property is KMutableProperty<*>, property is KProperty0<*>, property is KProperty1<*, *>,
            property is KProperty2<*, *, *>, property is Function<*>,
            property.contextParameters.map { listOf(it.index, it.name, it.findAnnotation<ContextTag>()?.text) },
            property.extensionReceiverParameter?.index, property.findParameterByName("code")?.index,
            property.call(*positional), property.callBy(inputs), read.name, read.property == property,
            read.parameters.map { it.kind }, read.contextParameters.map { it.name },
            read.call(*positional), read.callBy(args(read)), failure { property.call(owner) },
            failure { property.callBy(inputs - property.contextParameters.first()) },
        ))
        if (property is KMutableProperty<*>) {
            val write = property.setter
            val writeArgs = args(write)
            println("case context-property write-$name " + listOf(
                write.name, write.property == property, write.parameters.map { it.kind },
                write.contextParameters.map { it.name }, write.valueParameters.map { it.name },
                write.call(*positional, "first"), owner.description, write.callBy(writeArgs), owner.description,
                failure { write.callBy(writeArgs - write.contextParameters.last()) }, owner.writes,
            ))
        }
    }
}
