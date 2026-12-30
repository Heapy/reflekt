package cases

import kotlin.reflect.*
import kotlin.reflect.full.*
import kotlin.reflect.jvm.isAccessible

class StrictValue<T, C : CharSequence?, S : CharSequence> {
    fun accept(raw: T, sure: T & Any, maybe: T?, values: List<T & Any>): T & Any = sure
    fun <U> method(raw: U, sure: U & Any): U & Any = sure
    fun nest(values: MutableList<List<T & Any>>) = values
    fun chars(raw: C, sure: C & Any, bounded: S): C & Any = sure
}

fun compareStrictTypes() {
    val methods = StrictValue::class.declaredFunctions.associateBy { it.name }
    val nested = methods.getValue("nest")
    val rows = nested.valueParameters.single().type
    println("case definite-mutable " + listOf(
        rows == nested.returnType, rows.hashCode() == nested.returnType.hashCode(),
        rows.isSubtypeOf(typeOf<List<List<Any>>>()), rows.isSubtypeOf(typeOf<MutableList<*>>()),
        rows.isSubtypeOf(typeOf<MutableList<List<Any>>>()),
    ))
    for (name in listOf("accept", "method", "chars")) {
        val fn = methods.getValue(name)
        val types = fn.valueParameters.map { it.type }
        val raw = types[0]
        val sure = types[1]
        println("case definite-$name " + listOf(
            raw == sure, sure == fn.returnType, raw.classifier == sure.classifier,
            raw.isMarkedNullable, sure.isMarkedNullable, raw.isSubtypeOf(sure), raw.isSupertypeOf(sure),
            raw.isSubtypeOf(typeOf<Any>()), sure.isSubtypeOf(typeOf<Any>()),
            typeOf<CharSequence>().isSupertypeOf(sure), sure.isSubtypeOf(typeOf<Any?>()),
        ))
        if (name == "accept") {
            val maybe = types[2]
            val element = types[3].arguments.single().type!!
            println("case definite-nested " + listOf(
                element == sure, element == raw, element.isSubtypeOf(typeOf<Any>()),
                sure.isSubtypeOf(maybe), maybe.isSubtypeOf(sure), maybe.isSubtypeOf(raw),
                types[3].isSubtypeOf(typeOf<List<Any>>()),
            ))
        }
        if (name == "chars") println("case definite-bound " + types[2].isSubtypeOf(typeOf<CharSequence>()))
    }
}

open class Root
annotation class Label(val number: Int)

class Derived : Root() {
    override fun toString() = "derived"
}

@Suppress("UNCHECKED_CAST")
fun compareInherited(type: KClass<Root>, value: Root) {
    val functions = type.memberFunctions.sortedBy { it.name }
    for (fn in functions) {
        val result = when (fn.name) {
            "equals" -> fn.call(value, value) == true && fn.call(value, null) == false
            "hashCode" -> fn.call(value) == value.hashCode()
            "toString" -> fn.call(value) == value.toString() && (fn as (Root) -> String)(value) == value.toString()
            else -> error(fn.name)
        }
        val receiver = fn.instanceParameter!!
        println("case inherited " + listOf(fn.name, receiver.type.classifier == type, receiver.type.isMarkedNullable,
            fn.parameters.map { it.name }, fn.returnType.classifier?.let { (it as KClass<*>).simpleName },
            fn.isFinal, fn.isOpen, fn.isOperator, fn.visibility, result))
    }
}

fun compareFlags(type: KClass<*>) {
    println("case flags " + listOf(type.simpleName, type.isFinal, type.isOpen, type.isAbstract, type.isSealed,
        type.isData, type.isFun, type.isInner, type.isCompanion, type.isValue))
}

fun exercise(type: KClass<*>, value: Any?) {
    val ctor = type.primaryConstructor!!
    val arg = ctor.parameters.single()
    val instance = ctor.callBy(if (arg.isOptional) emptyMap() else mapOf(arg to value))
    val render = type.memberFunctions.single { it.name == "render" }
    val result = render.callBy(mapOf(render.instanceParameter!! to instance))
    val field = type.declaredMemberProperties.single().call(instance)
    val annotation = type.findAnnotation<Label>()?.number
    println("case ${type.simpleName} ${type.isSubclassOf(Root::class)} $annotation ${arg.isOptional} " +
        "${arg.type.classifier == String::class} ${arg.type.isMarkedNullable} $field $result")
}

@Repeatable annotation class Tag(val id: String)
@Tag("first") @Tag("second") class Tagged
interface Bound<out T : CharSequence>
interface Source<out T>
class TextSource : Source<String>

open class Endpoint {
    suspend fun handle(text: String = "default"): String = kotlin.coroutines.suspendCoroutine { continuation ->
        Thread { continuation.resumeWith(Result.success("reply $text")) }.start()
    }
}
class ChildEndpoint : Endpoint()
suspend fun fetch(id: Int = 7) = id + 1
suspend fun combine(label: String? = "default", vararg ids: Int) = label to ids.toList()
fun <T : CharSequence> echo(value: T): T = value

open class Access private constructor(private var hidden: String) {
    companion object { fun create() = Access("ok") }
    protected fun read() = hidden
    private suspend fun secret(prefix: String = ">") = prefix + hidden
    internal fun normalized() = hidden.uppercase()
    val deferred: String by lazy { "lazy" }
}

@Suppress("UNCHECKED_CAST")
suspend fun accessibility() {
    val type = Access::class
    val instance = Access.create()
    val ctor = type.primaryConstructor!!
    val read = type.declaredMemberFunctions.single { it.name == "read" }
    val normalized = type.declaredMemberFunctions.single { it.name == "normalized" }
    val hidden = type.declaredMemberProperties.single { it.name == "hidden" } as KMutableProperty1<Access, String>
    val deferred = type.declaredMemberProperties.single { it.name == "deferred" }
    println("case visibility " + listOf(ctor.visibility, read.visibility, normalized.visibility, hidden.visibility))
    println("case denied " + listOf(runCatching { ctor.call("new") }.isFailure, runCatching { read.call(instance) }.isFailure,
        runCatching { hidden.get(instance) }.isFailure, runCatching { deferred.getDelegate(instance) }.isFailure))
    val secret = type.declaredMemberFunctions.single { it.name == "secret" }
    val args = mapOf(secret.instanceParameter!! to instance)
    val denied = runCatching { secret.callSuspendBy(args) }.isFailure
    secret.isAccessible = true
    println("case privateSuspend " + listOf(denied, secret.callSuspendBy(args), secret.callSuspend(instance, "!")))
    read.isAccessible = true
    hidden.isAccessible = true
    ctor.isAccessible = true
    deferred.isAccessible = true
    hidden.set(instance, "edited")
    val delegate = deferred.getDelegate(instance) as Lazy<*>
    println("case granted " + listOf(read.call(instance), hidden.get(instance), normalized.call(instance),
        read.call(ctor.call("new")), delegate.isInitialized(), deferred.get(instance), delegate.isInitialized()))
    hidden.isAccessible = false
    println("case closed " + runCatching { hidden.get(instance) }.isFailure)
}

suspend fun main() {
    compareAnnotationDefaults()
    compareTargetErrors()
    compareArrayArguments()
    compareNumberBounds()
    compareInitialization()
    compareInitializationEdges()
    cases.staticinit.compareStaticInitialization()
    cases.staticinit.compareConversions()
    cases.valueslots.compareValueArguments(cases.valueslots.ValueArguments::class, cases.valueslots.ValueConstructor::class)
    cases.valueslots.compareValueUnboxing()
    cases.valueslots.compareInheritedValues()
    compareDelegate()
    modality()
    typeContracts()
    compareSuspendAccessors()
    cases.suspendresults.compareSuspendResults(cases.suspendresults.Responses::class)
    compareMutableTypes()
    compareCollectionParents()
    compareDirectConstruction()
    comparePrivateConstruction()
    compareMemberOrder(OrderChild::class)
    cases.construction.compareInitialization()
    compareContexts(ContextOwner::class)
    compareContextInheritance()
    compareContainerTypes(Containers::class)
    compareJvmTypes()
    accessorAnnotations(Sites::class)
    compareContracts(Contract::class)
    compareClassDispatch()
    compareBoundParameters()
    compareAccessorHandles(AccessorProbe::class)
    invocationErrors()
    cases.suspendunit.compareSuspendUnit()
    compareTypedInvocation()
    compareHiddenParent()
    DirectAccess().compare()
    val date = java.util.Date::class.createInstance()
    println("case java " + listOf(date::class == java.util.Date::class,
        java.util.Date::class.isSubclassOf(java.io.Serializable::class),
        java.util.Date::class.safeCast(date) === date))
    accessibility()
    compareInherited(Root::class, Derived())
    listOf(Root::class, Derived::class, Source::class, Access.Companion::class).forEach(::compareFlags)
    matrix()
    compareTypeShapes(TypeShapes::class)
    compareTypeMarks()
    val endpoint = Endpoint()
    val handler = Endpoint::class.memberFunctions.single { it.name == "handle" }
    println("case suspend " + listOf(handler.isSuspend, handler.callSuspend(endpoint, "now"),
        handler.callSuspendBy(mapOf(handler.instanceParameter!! to endpoint)),
        endpoint::handle.callSuspendBy(emptyMap()), ::fetch.callSuspendBy(emptyMap())))
    val child = ChildEndpoint()
    val inherited = ChildEndpoint::class.memberFunctions.single { it.name == "handle" }
    println("case inheritedSuspend " + listOf(inherited.callSuspend(child, "passed"),
        inherited.callSuspendBy(mapOf(inherited.instanceParameter!! to child))))
    val combine = ::combine
    println("case suspendArguments " + listOf(combine.callSuspendBy(emptyMap()),
        combine.callSuspendBy(mapOf(combine.parameters.first() to null)),
        combine.callSuspend(null, intArrayOf(2, 4))))
    println("case repeat " + Tagged::class.findAnnotations<Tag>().map { it.id })
    compareStrictTypes()
    compareForeignKeys()
    compareMemberAnnotations()
    compareClassAnnotations()
    compareStaticAccessors()
    compareDefiniteSupertypes()
    val star = typeOf<Array<List<*>>>()
    val expanded = typeOf<Array<List<Any?>>>()
    val strings = typeOf<Array<List<String>>>()
    val maps = typeOf<MutableList<Map<String, *>>>()
    val mapValues = typeOf<MutableList<Map<String, Any?>>>()
    println("case invariant-arguments " + listOf(
        star.isSubtypeOf(expanded), expanded.isSubtypeOf(star),
        strings.isSubtypeOf(expanded), expanded.isSubtypeOf(strings),
        maps.isSupertypeOf(mapValues), mapValues.isSupertypeOf(maps),
        typeOf<MutableList<Map<Int, *>>>().isSubtypeOf(mapValues),
    ))
    println("case types " + listOf(
        typeOf<TextSource>().isSubtypeOf(typeOf<Source<CharSequence>>()),
        typeOf<Source<Int>>().isSupertypeOf(typeOf<TextSource>()),
        typeOf<Source<*>>().isSupertypeOf(typeOf<Source<String>>()),
        typeOf<List<String>>().isSubtypeOf(typeOf<List<Any?>>()),
        typeOf<String?>().isSubtypeOf(typeOf<String>()),
        typeOf<List<*>>().isSubtypeOf(typeOf<List<Any?>>()),
        typeOf<List<*>>().isSubtypeOf(typeOf<List<Any>>()),
        typeOf<Bound<*>>().isSubtypeOf(typeOf<Bound<CharSequence>>()),
        typeOf<(Any) -> String>().isSubtypeOf(typeOf<(String) -> CharSequence>()),
        typeOf<(String) -> String>().isSubtypeOf(typeOf<(Any) -> CharSequence>()),
        typeOf<Array<String>>().isSubtypeOf(typeOf<Array<out CharSequence>>()),
        typeOf<Array<String>>().isSubtypeOf(typeOf<Array<CharSequence>>()),
    ))
}
