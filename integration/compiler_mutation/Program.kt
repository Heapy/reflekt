@file:OptIn(ExperimentalContextParameters::class)

package specimen

import external.*
import io.heapy.reflekt.Reflekt
import io.heapy.reflekt.portable.catalogOf
import kotlin.reflect.*
import kotlin.reflect.full.*
import kotlin.reflect.jvm.isAccessible

open class Parent<T>(val inherited: T) {
    open fun inheritedMethod() = inherited
}

class Child : Parent<String>("base") {
    private fun secret(n: Int = 7) = inherited + n
    fun sum(vararg values: Int) = values.sum()
    fun read(text: String) = text
    fun read(number: Int) = number.toString()
}

sealed class Outcome {
    data class Accepted(val count: Int) : Outcome()
    object Rejected : Outcome()
}

class Enclosing(val prefix: String) {
    inner class Entry(val key: String = "value") {
        fun encode() = prefix + key
    }
}

private fun dynamic(): KClass<Sample> = Sample::class

interface LeftMarker
interface RightMarker
class Widget(val code: Int = 33) : LeftMarker, RightMarker {
    fun label(delta: Int = 2) = "w" + (code + delta)
    val String.bound get() = this + code
}

class Secrets(val value: String) {
    private val label: String = value
    private fun String.decorate() = label + this
    fun <T> preserve(type: T) = type
}

enum class Phase {
    ALPHA, BETA;

    companion object {
        @JvmStatic fun default() = ALPHA
    }
}

class Joined : Library(), Marker
annotation class Codes(val entries: IntArray)

fun topLevelIdentity(prefix: String) = prefix
@Mark(18) val topLevelCode = 16

open class Introduction {
    open fun introduce(prefix: String = "default") = prefix
}

class Inherited : Introduction()

class Aggregate {
    fun sizeOf(items: Collection<String>) = items.size
    fun distinct(items: Set<String>) = items.size
    fun enumValue(phase: Phase) = phase.ordinal
    fun <T : CharSequence> typed(value: T) = value
    fun widen(value: Long) = value + 1
    fun fail(): String = throw IllegalStateException("inside target")
}

class Shell {
    companion object
    class Item
}

object EmptyObject
sealed class Token
class TextToken : Token()

class Secondary {
    constructor()
    constructor(value: String) { require(value.isNotEmpty()) }
}

suspend fun main(args: Array<String>) {
    val oracle = args.first() == "oracle"
    val selected = args.getOrNull(1)
    suspend fun probe(id: String, sample: suspend () -> Any?) {
        if (selected == null || selected == id) runSample(id, sample)
    }
    probe("class.literal") {
        observe(1, "class.literal", 1)
        listOf(Sample::class.simpleName, Sample::class.qualifiedName, Sample::class.isFinal, Sample::class.isOpen)
    }
    probe("class.dynamic") {
        val c = observe(dynamic(), "class.dynamic", 2)
        listOf(c.simpleName, c.isAbstract, c.isSealed, c.isData, c.isInner, c.visibility)
    }
    probe("class.subtype") { observe(Child::class, "class.subtype", 3).isSubclassOf(Parent::class) }
    probe("class.instance") { Sample::class.isInstance(observe(Sample(), "class.instance", 4)) }
    probe("class.safeCast") { Sample::class.safeCast(observe(Child(), "class.safeCast", 5)) == null }
    probe("class.singleton") { observe(Singleton::class, "class.singleton", 6).objectInstance === Singleton }
    probe("class.companion") { observe(dynamic(), "class.companion", 7).companionObjectInstance === Sample.Companion }
    probe("class.nested") { observe(dynamic(), "class.nested", 8).nestedClasses.map { it.simpleName }.sortedBy { it } }
    probe("class.sealed") { observe(Outcome::class, "class.sealed", 9).sealedSubclasses.map { it.simpleName }.sortedBy { it } }
    probe("class.annotations") { observe(dynamic(), "class.annotations", 10).findAnnotations<Mark>().map { it.id } }
    probe("class.create") {
        observe(1, "class.create", 11)
        Sample::class.createInstance().value
    }
    probe("class.literalProperties") {
        observe(1, "class.literalProperties", 12)
        Sample::class.memberProperties.map { it.name }.sorted()
    }
    probe("constructor.call") { observe(dynamic(), "constructor.call", 13).constructors.single().call(42).value }
    probe("constructor.defaults") { observe(dynamic(), "constructor.defaults", 14).primaryConstructor!!.callBy(emptyMap()).value }
    probe("constructor.inner") {
        val function = observe(Enclosing.Entry::class, "constructor.inner", 15).constructors.single()
        function.callBy(mapOf(function.parameters.first() to Enclosing("outer-"))).encode()
    }
    probe("constructor.parameters") {
        observe(Outcome.Accepted::class, "constructor.parameters", 16).constructors.single().parameters.map { it.name to it.isOptional }
    }
    probe("method.fused") { observe(dynamic(), "method.fused", 17).members.single { it.name == "plus" }.call(Sample(), 3) }
    probe("method.defaults") {
        val f = observe(dynamic(), "method.defaults", 18).memberFunctions.single { it.name == "plus" }
        f.callBy(mapOf(f.instanceParameter!! to Sample()))
    }
    probe("method.annotation") {
        observe(dynamic(), "method.annotation", 19).members.single { it.name == "plus" }.findAnnotation<Mark>()?.id
    }
    probe("method.context") {
        observe(dynamic(), "method.context", 20).members.single { it.name == "labelled" }.contextParameters.map { it.name }
    }
    probe("method.extension") {
        observe(dynamic(), "method.extension", 21).memberExtensionFunctions.single { it.name == "append" }.call(Sample(), "s")
    }
    probe("method.suspend") {
        observe(dynamic(), "method.suspend", 22).members.single { it.name == "delay" }.callSuspend(Sample(), 6)
    }
    probe("method.suspendBy") {
        val f = observe(dynamic(), "method.suspendBy", 23).members.single { it.name == "delay" }
        f.callSuspendBy(mapOf(f.parameters.first() to Sample(), f.parameters.last() to 8))
    }
    probe("method.access") {
        val f = observe(Child::class, "method.access", 24).declaredMemberFunctions.single { it.name == "secret" }
        f.isAccessible = true
        try {
            f.call(Child(), 9)
        } finally {
            f.isAccessible = false
        }
    }
    probe("method.overloads") {
        observe(Child::class, "method.overloads", 25).members.filter { it.name == "read" }.map {
            it.parameters.last().type.classifier.let { type -> (type as KClass<*>).simpleName }
        }.sortedBy { it }
    }
    probe("method.vararg") {
        val f = observe(Child::class, "method.vararg", 26).members.single { it.name == "sum" }
        listOf(f.call(Child(), intArrayOf(2, 4)), f.callBy(mapOf(f.instanceParameter!! to Child())))
    }
    probe("method.inherited") {
        observe(Child::class, "method.inherited", 27).members.single { it.name == "inheritedMethod" }.call(Child())
    }
    probe("property.mutable") {
        val value = Sample()
        val p = observe(dynamic(), "property.mutable", 28).memberProperties.single { it.name == "value" } as KMutableProperty1<*, *>
        p.setter.call(value, 31)
        p.getter.call(value)
    }
    probe("property.extension") {
        observe(dynamic(), "property.extension", 29).memberExtensionProperties.single { it.name == "lengthPlus" }.getter.call(Sample(), "abc")
    }
    probe("property.get") { observe(dynamic(), "property.get", 30).memberProperties.single { it.name == "token" }.get(Sample()) }
    probe("property.inherited") { observe(Child::class, "property.inherited", 31).memberProperties.single { it.name == "inherited" }.get(Child()) }
    probe("type.parameter") { observe(Box::class, "type.parameter", 32).typeParameters.map { it.name to it.variance } }
    probe("type.upperBound") {
        val bound = observe(Box::class, "type.upperBound", 33).typeParameters.single().upperBounds.single().classifier
        bound == CharSequence::class
    }
    probe("type.nullability") { observe(dynamic(), "type.nullability", 34).createType(nullable = true).isMarkedNullable }
    probe("type.relation") {
        val from = observe(Child::class, "type.relation", 35).starProjectedType
        from.isSubtypeOf(Parent::class.starProjectedType)
    }
    probe("reference.bound") { observe(Sample(13)::plus, "reference.bound", 36).call(8) }
    probe("reference.unbound") { observe(Sample::plus, "reference.unbound", 37).parameters.map { it.kind to it.isOptional } }
    probe("reference.topLevel") { observe(::source, "reference.topLevel", 38).call(5) }
    probe("report.java") { observe(Sample::class.java, "report.java", 39).getDeclaredMethod("getValue").name }
    probe("literal.visibility") {
        observe(1, "literal.visibility", 41)
        Widget::class.visibility
    }
    probe("literal.members") {
        observe(1, "literal.members", 42)
        Widget::class.members.single { it.name == "label" }.call(Widget(), 1)
    }
    probe("literal.memberFunctions") {
        observe(1, "literal.memberFunctions", 43)
        Widget::class.memberFunctions.map { it.name }.sorted()
    }
    probe("literal.properties") {
        observe(1, "literal.properties", 44)
        Widget::class.memberProperties.map { it.name }.sorted()
    }
    probe("literal.ctor") {
        observe(1, "literal.ctor", 45)
        Widget::class.constructors.single().call(8).code
    }
    probe("literal.enum") { observe(Phase::class, "literal.enum", 46).staticFunctions.map { it.name }.sorted() }
    probe("literal.jvmStatic") {
        observe(Phase.Companion::class, "literal.jvmStatic", 47).members.single { it.name == "default" }.call(Phase.Companion).toString()
    }
    probe("literal.sameFileRead") {
        val key: KProperty1<Widget, Int> = Widget::code
        key.get(observe(Widget(), "literal.sameFileRead", 48))
    }
    probe("annotation.payload") {
        val entries = observe(IndexedBag::class, "annotation.payload", 49).findAnnotation<Codes>()!!.entries
        listOf(entries.size, entries.first(), entries.sum(), entries.last())
    }
    probe("declaration.topLevel") { observe(::topLevelIdentity, "declaration.topLevel", 50).call("input") }
    probe("declaration.property") { observe(::topLevelCode, "declaration.property", 51).get() }
    probe("meta.generic") {
        observe(Secrets::class, "meta.generic", 52).declaredMemberFunctions.single { it.name == "preserve" }.typeParameters.map { it.name }
    }
    probe("constructor.dsl") {
        val value = observe(4, "constructor.dsl", 53)
        val factory: (Int) -> Widget = if (oracle) ::Widget else Reflekt.constructor<Widget, (Int) -> Widget>()
        factory(value).code
    }
    probe("constructor.binary") {
        observe(1, "constructor.binary", 54)
        Library::class.createInstance().remote
    }
    probe("constructor.required") {
        observe(1, "constructor.required", 55)
        try {
            Required::class.createInstance().remote
        } catch (_: IllegalArgumentException) {
            "missing-default"
        }
    }
    probe("member.binary") {
        observe(1, "member.binary", 56)
        Joined::class.memberProperties.map { it.name }.sorted()
    }
    probe("portable.subtypes") {
        observe(1, "portable.subtypes", 57)
        val names = if (oracle) {
            listOf(Sample::class, Singleton::class, Widget::class).filter { it.isSubclassOf(Base::class) }
        } else {
            catalogOf(Sample::class, Singleton::class, Widget::class).subtypesOf(Base::class).map { it.type }
        }
        names.map { it.simpleName }.sortedBy { it }
    }
    probe("portable.annotation") {
        observe(1, "portable.annotation", 58)
        val names = if (oracle) {
            listOf(Sample::class, Singleton::class).filter { it.hasAnnotation<Mark>() }
        } else {
            catalogOf(Sample::class, Singleton::class).annotatedWith(Mark::class).map { it.type }
        }
        names.map { it.simpleName }.sortedBy { it }
    }
    probe("portable.create") {
        observe(1, "portable.create", 59)
        if (oracle) Widget::class.createInstance().code else (catalogOf(Widget::class).types.single().create() as Widget).code
    }
    probe("index.strictDescendants") {
        observe(1, "index.strictDescendants", 60)
        val declarations = if (oracle) listOf(Sample::class, Singleton::class) else Reflekt.subtypesOf(Base::class)
        declarations.map { it.qualifiedName }.sortedBy { it }
    }
    probe("index.topProperties") {
        observe(::topLevelCode, "index.topProperties", 61).findAnnotation<Mark>()?.id
    }
    probe("index.declaredProperties") {
        observe(1, "index.declaredProperties", 70)
        val found = if (oracle) Widget::class.declaredMembers.filterIsInstance<KProperty<*>>()
            else Reflekt.properties().declaredIn(Widget::class).toList()
        found.map { it.name }.sorted()
    }
    probe("index.topFunctions") {
        observe(1, "index.topFunctions", 62)
        val found = if (oracle) listOf(::topLevelIdentity) else Reflekt.topLevelFunctions()
        found.map { it.name }.filter { it == "topLevelIdentity" }
    }
    probe("method.inheritedDefault") {
        val f = observe(Inherited::class, "method.inheritedDefault", 63).members.single { it.name == "introduce" }
        f.callBy(mapOf(f.instanceParameter!! to Inherited()))
    }
    probe("signature.collection") {
        observe(Aggregate::class, "signature.collection", 64).members.single { it.name == "sizeOf" } == Aggregate::sizeOf
    }
    probe("class.noPrimary") { observe(Secondary::class, "class.noPrimary", 65).primaryConstructor == null }
    probe("method.targetFailure") {
        val f = observe(Aggregate::class, "method.targetFailure", 66).members.single { it.name == "fail" }
        try {
            f.call(Aggregate())
            "no failure"
        } catch (failure: java.lang.reflect.InvocationTargetException) {
            failure.cause?.let { it.javaClass.name + "/" + it.message }
        }
    }
    probe("method.badArguments") {
        val f = observe(Aggregate::class, "method.badArguments", 67).members.single { it.name == "sizeOf" }
        try {
            f.call(Aggregate(), 17)
            "no failure"
        } catch (_: IllegalArgumentException) {
            "invalid arguments"
        }
    }
    probe("type.parentSubstitution") {
        val relation = observe(Child::class, "type.parentSubstitution", 68).supertypes.first { it.classifier == Parent::class }
        relation.arguments.single().type?.classifier == String::class
    }
    probe("method.ordinaryReceiver") {
        val f = observe(Widget::class, "method.ordinaryReceiver", 69).members.single { it.name == "label" }
        listOf(f.parameters.map { it.kind }, f.valueParameters.map { it.isOptional })
    }
    probe("class.data") {
        val c = observe(Outcome.Accepted::class, "class.data", 71)
        listOf(c.isData, c.isFinal, c.isAbstract)
    }
    probe("class.plainNested") {
        val c = observe(Shell::class, "class.plainNested", 72)
        listOf(c.nestedClasses.map { it.simpleName }.sortedBy { it }, c.companionObject == Shell.Companion::class)
    }
    probe("class.plainObject") {
        val c = observe(EmptyObject::class, "class.plainObject", 73)
        listOf(c.objectInstance === EmptyObject, c.isFinal)
    }
    probe("class.plainSealed") {
        val c = observe(Token::class, "class.plainSealed", 74)
        listOf(c.isSealed, c.sealedSubclasses.map { it.simpleName })
    }
    probe("signature.set") {
        observe(Aggregate::class, "signature.set", 75).members.single { it.name == "distinct" } == Aggregate::distinct
    }
    probe("signature.enum") {
        observe(Aggregate::class, "signature.enum", 76).members.single { it.name == "enumValue" } == Aggregate::enumValue
    }
    probe("signature.upperBound") {
        val reference: KFunction2<Aggregate, String, String> = Aggregate::typed
        observe(Aggregate::class, "signature.upperBound", 77).members.single { it.name == "typed" } == reference
    }
    probe("method.currentOwner") {
        val f = observe(Child::class, "method.currentOwner", 78).members.single { it.name == "inheritedMethod" }
        listOf(f.instanceParameter?.type?.classifier == Child::class, f.returnType.classifier == String::class)
    }
    probe("method.widen") {
        val f = observe(Aggregate::class, "method.widen", 79).members.single { it.name == "widen" }
        f.call(Aggregate(), 4.toByte())
    }
    probe("type.parentKinds") {
        val c = observe(Child::class, "type.parentKinds", 80)
        val classes: List<*> = c.superclasses
        val types: List<*> = c.supertypes
        listOf(classes.single() == Parent::class, types.single() is KType)
    }
    probe("literal.propertyParameters") {
        observe(1, "literal.propertyParameters", 81)
        val properties: Collection<KProperty<*>> = Widget::class.memberProperties
        properties.map { p -> p.name to p.parameters.map { it.kind } }.sortedBy { it.first }
    }
}
