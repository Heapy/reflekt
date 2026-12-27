package cases

import kotlin.reflect.*
import kotlin.reflect.full.*
import kotlin.reflect.jvm.isAccessible

class Raised(val error: Throwable) {
    var count = 0
    fun sync(): String { count++; throw error }
    fun defaulted(flag: Int = 0): Int { count += flag + 1; throw error }
    suspend fun async(): String { count++; throw error }
    val property: String get() { count++; throw error }
}

private class ArtificialError : VirtualMachineError()

suspend fun compareTargetErrors() {
    val type = Raised::class
    val sync = type.members.single { it.name == "sync" }
    val default = type.members.single { it.name == "defaulted" }
    val slot = default.parameters.first()
    val async = type.members.single { it.name == "async" }
    val prop = type.members.single { it.name == "property" } as KProperty1<Raised, *>
    for (error in listOf(
        AssertionError(), LinkageError(), NoClassDefFoundError(), ExceptionInInitializerError(),
        ArtificialError(), ThreadDeath(),
    )) {
        val target = Raised(error)
        suspend fun failure(call: suspend () -> Any?): String {
            val value = checkNotNull(runCatching { call() }.exceptionOrNull())
            return when {
                value === error -> "unwrapped"
                value.cause === error -> value.javaClass.simpleName
                else -> "lost"
            }
        }
        val caught = listOf(
            failure { sync.call(target) },
            failure { default.callBy(mapOf(slot to target)) },
            failure { async.callSuspend(target) },
            failure { prop.get(target) },
        )
        println("case target-error ${error.javaClass.simpleName} $caught ${target.count}")
    }
}

class BrokenInitializer {
    companion object { init { error("class initialization") } }
}

fun compareInitialization() {
    val ctor = BrokenInitializer::class.constructors.single()
    repeat(2) {
        val error = checkNotNull(runCatching { ctor.call() }.exceptionOrNull())
        println("case class-init " + listOf(error.javaClass.simpleName, error.cause?.javaClass?.simpleName))
    }
}

class DelegateShape {
    var value = 7
    val token by lazy { "result" }
}

fun compareDelegate() {
    val subject = DelegateShape()
    val found = DelegateShape::class.declaredMemberProperties.single { it.name == "value" }
    for (plain in listOf(found, DelegateShape::value)) {
        println("case no-delegate " + runCatching { plain.getDelegate(subject) }.fold({ it }, { it.javaClass.name }))
    }
    val custom = object : KProperty1<DelegateShape, Int> by DelegateShape::value {
        override fun getDelegate(receiver: DelegateShape) = receiver
    }
    val handle: KProperty1<DelegateShape, Int> = custom
    check(handle.getDelegate(subject) === subject)
    val token = DelegateShape::token
    for (enabled in listOf(false, true, false)) {
        token.isAccessible = enabled
        val observed = runCatching { (token.getDelegate(subject) as Lazy<*>).isInitialized() }
        println("case referenced-delegate $enabled " + observed.fold({ it }, { (it.cause ?: it).javaClass.name }))
    }

    val owner = Access.create()
    val property = Access::class.declaredMemberProperties.single { it.name == "deferred" } as KProperty1<Any?, *>
    for (enable in listOf(false, true, false)) {
        property.isAccessible = enable
        val results = listOf("other", null, owner).map { receiver ->
            runCatching { property.getDelegate(receiver) }.fold({ (it as Lazy<*>).isInitialized() }, {
                val cause = it.cause ?: it
                cause.javaClass.simpleName
            })
        }
        println("case delegate-check $enable $results")
    }
}

annotation class Token
enum class Ordinary { A, B }
enum class Specialized {
    A { override fun number() = 1 },
    B;
    open fun number() = 0
}
enum class AbstractEnum {
    A { override fun number() = 2 };
    abstract fun number(): Int
}

fun modality() {
    fun checkLabel(type: KClass<*>) = listOf(type.isAbstract, type.isFinal, type.isOpen)
    println("case modality " + listOf(Token::class, Ordinary::class, Specialized::class, AbstractEnum::class).map(::checkLabel))
    println("case literal-modality " + listOf(
        Token::class.isAbstract, Token::class.isFinal, Token::class.isOpen,
        Ordinary::class.isAbstract, Ordinary::class.isFinal, Ordinary::class.isOpen,
        Specialized::class.isAbstract, Specialized::class.isFinal, Specialized::class.isOpen,
        AbstractEnum::class.isAbstract, AbstractEnum::class.isFinal, AbstractEnum::class.isOpen,
    ))
}

open class OuterInit {
    companion object { init { throw AssertionError("outer initialization") } }
}
class DerivedInit : OuterInit()
class LaterInit {
    companion object { init { error("another class fails") } }
}
class EnteredConstructor(val error: Throwable) {
    init { throw error }
}
class TriggersInit {
    fun trigger() = LaterInit()
}

fun compareInitializationEdges() {
    compareConstructorOrigins()
    val child = DerivedInit::class.constructors.single()
    val started = EnteredConstructor::class.constructors.single()
    val trigger = TriggersInit::class.members.single { it.name == "trigger" }
    for (error in listOf(
        LinkageError(), NoClassDefFoundError(),
        ExceptionInInitializerError(IllegalArgumentException()), ArtificialError(), ThreadDeath(),
    )) {
        val wrapped = checkNotNull(runCatching { started.call(error) }.exceptionOrNull())
        println("case entered-ctor " + listOf(error.javaClass.simpleName, wrapped.javaClass.simpleName, wrapped.cause === error))
    }
    repeat(2) {
        val ctor = checkNotNull(runCatching { child.call() }.exceptionOrNull())
        val inner = checkNotNull(runCatching { trigger.call(TriggersInit()) }.exceptionOrNull())
        println("case entry " + listOf(ctor.javaClass.simpleName, inner.javaClass.simpleName, inner.cause?.javaClass?.simpleName))
    }
}

private object EntryTrace {
    val events = StringBuilder()
    val silent = object : Error("silent", null, false, false) {}
    val other = object : Error("other", null, false, false) {}
    val missing = object : NoClassDefFoundError() {
        override val cause: Throwable?
            get() {
                events.append("cause!")
                error("do not inspect the cause")
            }
    }
    val hostile = object : Error("hostile") {
        override fun getStackTrace(): Array<StackTraceElement> {
            events.append("stack!")
            error("do not inspect the target's trace")
        }
    }
}

class DefaultThrows(val value: Int = produce()) {
    companion object {
        init { EntryTrace.events.append("static") }
    }
    init { EntryTrace.events.append("body") }
}

private fun produce(): Int {
    EntryTrace.events.append("default")
    throw EntryTrace.silent
}

class DefaultAndStaticFail(val value: Int = produce()) {
    companion object {
        init { EntryTrace.events.append("static"); throw EntryTrace.other }
    }
    init { EntryTrace.events.append("body") }
}

private fun value(tag: String, result: Int): Int {
    EntryTrace.events.append(tag)
    return result
}

class MultiDefault(
    val a: Int = value("a", 3),
    val b: Int = value("b", a + 1),
    val c: Int = try { error("recover") } catch (_: IllegalStateException) { value("c", b + 1) },
    val compute: () -> Int = { a + b + c },
    val result: Int = runCatching { error("recover") }.getOrElse { value("d", compute()) },
) {
    companion object {
        init { EntryTrace.events.append("static") }
    }
    init { EntryTrace.events.append("body") }
}

class CauseThrows {
    init { EntryTrace.events.append("body"); throw EntryTrace.missing }
}

class ConstructorThrows {
    init { EntryTrace.events.append("body"); throw EntryTrace.hostile }
}

class SilentInitializer {
    companion object {
        init { EntryTrace.events.append("static"); throw EntryTrace.silent }
    }
    init { EntryTrace.events.append("body") }
}

class FailedInsideConstructor {
    init { EntryTrace.events.append("body"); SilentInitializer() }
}

class LiteralInitializer {
    companion object {
        init { EntryTrace.events.append("static"); throw EntryTrace.silent }
    }
}

private fun compareConstructorOrigins() {
    fun observe(name: String, expected: Error, call: () -> Any?) {
        EntryTrace.events.clear()
        val failure = checkNotNull(runCatching(call).exceptionOrNull())
        val outcome = when {
            failure === expected -> "original"
            failure.javaClass.name == "java.lang.reflect.InvocationTargetException" ->
                "wrapped:" + if (failure.cause === expected) "original" else failure.cause?.javaClass?.simpleName
            else -> failure.javaClass.simpleName
        }
        println("case ctor-origin $name $outcome ${EntryTrace.events}")
    }
    fun indexed(owner: KClass<*>): () -> Any? {
        val ctor = owner.constructors.single()
        return { ctor.call() }
    }
    fun omitted(owner: KClass<*>): () -> Any? {
        val ctor = owner.constructors.single()
        return { ctor.callBy(emptyMap()) }
    }
    val multiple = omitted(MultiDefault::class)
    val cause = indexed(CauseThrows::class)
    val default = omitted(DefaultThrows::class)
    val both = omitted(DefaultAndStaticFail::class)
    val silent = indexed(SilentInitializer::class)
    val hostile = indexed(ConstructorThrows::class)
    val nested = indexed(FailedInsideConstructor::class)
    repeat(2) {
        EntryTrace.events.clear()
        val instance = multiple() as MultiDefault
        println("case ctor-origin many ${instance.result} ${EntryTrace.events}")
        observe("cause", EntryTrace.missing, cause)
        observe("default", EntryTrace.silent, default)
        observe("both", EntryTrace.other, both)
        observe("hostile", EntryTrace.hostile, hostile)
        observe("silent", EntryTrace.silent, silent)
        observe("nested", EntryTrace.silent, nested)
        observe("literal", EntryTrace.silent) { LiteralInitializer::class.createInstance() }
    }
}
