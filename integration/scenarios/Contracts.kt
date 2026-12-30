package cases

import kotlin.reflect.KClass
import kotlin.reflect.full.instanceParameter
import kotlin.reflect.full.isSubclassOf
import kotlin.reflect.full.isSuperclassOf
import kotlin.reflect.full.memberProperties
import kotlin.reflect.full.declaredMemberFunctions
import kotlin.reflect.jvm.isAccessible
import kotlin.reflect.full.declaredMembers
import kotlin.reflect.full.functions
import kotlin.reflect.full.memberFunctions
import kotlin.reflect.full.staticFunctions
import kotlin.reflect.full.staticProperties

class Basic(val number: Int) {
    fun plus(delta: Int = 7) = number + delta
    fun self() = this
    val isReady get() = number > 0
    @get:JvmName("renamed") val alias get() = number
    fun doubled(input: Int?) = input?.times(2)
    fun text(prefix: String) = prefix + number
}

class Empty
class OneProperty(val id: Int)
annotation class FrontMarker
annotation class BackMarker
interface FirstParent
interface SecondParent
@FrontMarker @BackMarker
class HolderWithMarkers : FirstParent, SecondParent {
    class First
    class Second
}

class ScalarContainer {
    annotation class Marker
}

annotation class ScalarName(val name: String)
annotation class ScalarSymbol(val symbol: Char)
annotation class ScalarNumber(val value: Int)
annotation class ScalarType(val type: KClass<*>)
annotation class ScalarOuter(val item: ScalarName = ScalarName("nested"))

@FrontMarker
@ScalarContainer.Marker
@ScalarName("line\n")
@ScalarSymbol('\t')
@ScalarNumber(7)
@ScalarType(Array<String>::class)
@ScalarOuter
class ScalarOwner

private fun spelling(values: List<Annotation>) = values.map {
    it.toString().replace("\n", "<LF>").replace("\t", "<TAB>")
}.sorted()

private inline fun <reified T : Annotation> selectedScalar() = ScalarOwner::class.annotations.filterIsInstance<T>().single()

private fun compareScalarAnnotations(owner: KClass<*>) {
    val literal = spelling(ScalarOwner::class.annotations)
    val indexed = spelling(owner.annotations)
    val nested = selectedScalar<ScalarOuter>().item
    println("case scalarAnnotations " + listOf(literal, indexed, nested))
}

private fun compareLiteralLists() {
    compareScalarAnnotations(ScalarOwner::class)
    var evaluations = 0
    val properties = OneProperty::class.memberProperties
    val results = listOf(-1, 0, 1, Int.MAX_VALUE).map { index ->
        runCatching { properties.elementAt(index.also { evaluations++ }).name }
            .getOrElse { it.javaClass.simpleName }
    }
    val shapes = listOf(
        Empty::class.memberProperties, properties, Basic::class.memberProperties, Basic::class.declaredMembers,
        HolderWithMarkers::class.annotations, HolderWithMarkers::class.supertypes,
        HolderWithMarkers::class.nestedClasses,
    )
    val failures = shapes.map { shape ->
        listOf(-1, shape.size, Int.MAX_VALUE).map { index ->
            runCatching { shape.elementAt(index) }.exceptionOrNull()?.javaClass?.simpleName
        }
    }
    println("case literalLists " + listOf(shapes.map { it.size }, results, evaluations, failures))
}

@Suppress("UNCHECKED_CAST")
private fun checkPlainClass(type: KClass<Basic>) {
    val constructor = type.constructors.single()
    val value = constructor.call(10)
    val method = type.members.single { it.name == "plus" }
    val property = type.memberProperties.single { it.name == "number" }
    val ready = type.memberProperties.single { it.name == "isReady" }
    val typed = method as (Basic, Int) -> Int
    println("case simpleHandles " + listOf(
        constructor == ::Basic, ::Basic == constructor, method == Basic::plus, Basic::plus == method,
        property == Basic::number, Basic::number == property, ready == Basic::isReady,
        method.callBy(mapOf(method.parameters.first() to value)), typed(value, 6), property.get(value),
        ready.get(value), type.members.single { it.name == "self" }.call(value) === value,
    ))
    val boxed = type.members.single { it.name == "doubled" }
    val text = type.members.single { it.name == "text" }
    val renamed = type.memberProperties.single { it.name == "alias" }
    val emptyType = Empty::class
    val empty = emptyType.constructors.single()
    println("case simpleSignatures " + listOf(
        empty == ::Empty, (empty as () -> Empty)()::class == Empty::class,
        boxed == Basic::doubled, boxed.call(value, null), boxed.call(value, 6),
        renamed == Basic::alias, renamed.get(value), text == Basic::text, text.call(value, "#"),
    ))
    val inherited = type.members.filter { it.name in listOf("equals", "hashCode", "toString") }.sortedBy { it.name }
    println("case simpleFacts " + listOf(
        type.annotations.size, type.nestedClasses.size, type.typeParameters.size, type.sealedSubclasses.size,
        type.supertypes.map { (it.classifier as KClass<*>).qualifiedName },
        inherited.map { fn -> listOf(fn.name, fn.isOpen, fn.parameters.map { listOf(it.kind, it.name,
            (it.type.classifier as KClass<*>).qualifiedName, it.type.isMarkedNullable) }) },
        inherited.first { it.name == "equals" }.call(value, null),
    ))
}

enum class Shade { LIGHT, DARK }

class EntriesOwner {
    var entries: String = ""
        internal set
}

class Contract(val id: Int) {
    var count = id
        private set
    private fun hidden() = count

    fun apply(first: Int, second: Int = id + first) = first to second
    fun overload(arg: Int) = arg
    fun overload(arg: String) = arg
}

interface Names : List<String>

/** Reflective selection must finish before call arguments are evaluated. */
fun compareContracts(source: KClass<Contract>) {
    val names: KClass<*> = Names::class
    println("case mappedClasses " + listOf(Names::class.isSubclassOf(MutableList::class),
        names.isSubclassOf(MutableList::class), MutableList::class.isSuperclassOf(Names::class)))
    checkPlainClass(Basic::class)
    compareLiteralLists()
    fun statics(owner: KClass<*>) =
        owner.staticFunctions.map { it.name }.sorted() to owner.staticProperties.map { it.name }.sorted()
    println("case statics " + listOf(statics(source), statics(Shade::class)))
    val enum = Shade::class
    val values = enum.staticFunctions.single { it.name == "values" }
    val valueOf = enum.staticFunctions.single { it.name == "valueOf" }
    val entries = enum.staticProperties.single { it.name == "entries" }
    fun entriesOf(type: KClass<*>) = type.staticProperties.single { it.name == "entries" }
    val literal = Shade::class.staticProperties.single { it.name == "entries" }
    val getters = listOf(entriesOf(enum), literal, Shade::entries).map { it.visibility to it.getter.visibility }
    println("case enumGetters $getters")
    val instance = EntriesOwner::class.members.single { it.name == "entries" } as kotlin.reflect.KMutableProperty<*>
    val accessors = listOf(instance, EntriesOwner::entries, EntriesOwner()::entries)
    println("case entriesAccessors " + accessors.map { it.getter.visibility to it.setter.visibility })
    println("case enum " + listOf((values.call() as Array<*>).toList(), valueOf.call("DARK"),
        valueOf.parameters.map { it.name }))
    // Kotlin 2.4.21 Full treats the static getter as an instance method. Assert its exact result separately.
    println("enum entries " + runCatching { entries.call() }.fold({ it.toString() }, { it::class.simpleName }))
    println("case enumMembers " + listOf(enum.members, enum.declaredMembers, enum.functions,
        enum.memberFunctions, enum.memberProperties).map { collection -> collection.map { it.name }.sorted() })
    val protectedNames = if (Runtime.version().feature() < 18) listOf("clone", "finalize") else listOf("clone")
    val protected = enum.members.filter { it.name == "clone" || it.name == "finalize" }.sortedBy { it.name }
    check(protected.map { it.name } == protectedNames)
    for (fn in protected) {
        val restricted = runCatching { fn.isAccessible = true }
        println("case enumProtected ${fn.name} ${fn.visibility} " +
            listOf(restricted.exceptionOrNull()?.let { it::class.simpleName }, fn.isAccessible))
    }
    val first = source.memberProperties.single { it.name == "count" }
    val second = source.memberProperties.single { it.name == "count" }
    val hidden = source.declaredMemberFunctions.single { it.name == "hidden" }
    val hiddenAgain = source.declaredMemberFunctions.single { it.name == "hidden" }
    val directReference = Contract::count
    println("case identity " + listOf(first == second, directReference == first, first == directReference,
        directReference in source.memberProperties, first.hashCode() == directReference.hashCode(),
        hidden == hiddenAgain, setOf(hidden, hiddenAgain).size, mapOf(first to 1)[second]))
    val id = source.memberProperties.single { it.name == "id" }
    val before = id.isAccessible
    id.isAccessible = true
    val enabled = id.isAccessible
    id.isAccessible = false
    println("case publicAccess " + listOf(before, enabled, id.isAccessible, id.call(Contract(8))))

    val trace = mutableListOf<String>()
    fun type() = source.also { trace += "type" }
    fun input() = 3.also { trace += "argument" }
    val receiver = type().constructors.single().call(input())
    val method = type().members.single { it.name == "apply" }
    val defaults = method.callBy(mapOf(method.instanceParameter!! to receiver, method.parameters[1] to input()))
    val direct = type().members.single { it.name == "apply" }.call(receiver, input(), input())
    fun failure(block: () -> Any?): String? = runCatching(block).exceptionOrNull()?.let { it::class.simpleName }
    val errors = listOf(
        failure { type().members.single { it.name == "missing" }.call(input()) },
        failure { type().members.single { it.name == "overload" }.call(input()) },
        failure { method.callBy(emptyMap()) },
        failure { method.call(receiver) },
        failure { method.call(receiver, 1, 2, 3) },
        failure { type().constructors.single().call() },
    )
    var tested = 0
    type().members.single { tested++; it.name == "id" }
    println("case evaluation " + listOf(defaults, direct, trace, errors, tested == source.members.size))
}
