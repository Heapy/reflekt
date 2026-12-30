package cases

import kotlin.reflect.KMutableProperty
import kotlin.reflect.KParameter

private val memberEvents = mutableListOf<String>()

enum class MethodSignal { READY; init { memberEvents += "method" } }
enum class ParameterSignal { READY; init { memberEvents += "input" } }
enum class ConstructorSignal { READY; init { memberEvents += "constructor" } }
enum class PropertySignal { READY; init { memberEvents += "property" } }
enum class GetterSignal { READY; init { memberEvents += "getter" } }
enum class SetterSignal { READY; init { memberEvents += "setter" } }
enum class BrokenSignal {
    READY;
    init {
        memberEvents += "broken"
        error("member annotation")
    }
}

annotation class ReadMethod(val signal: MethodSignal)
annotation class InputSignals(val values: Array<ParameterSignal> = [ParameterSignal.READY])
annotation class ReadInput(val signals: InputSignals = InputSignals())
annotation class ReadConstructor(val signal: ConstructorSignal)
annotation class ReadProperty(val signal: PropertySignal)
annotation class ReadGetter(val signal: GetterSignal)
annotation class ReadSetter(val signal: SetterSignal)
annotation class ReadBroken(val signal: BrokenSignal)

class TimedMember @ReadConstructor(ConstructorSignal.READY) constructor(val id: String = "fresh") {
    @ReadMethod(MethodSignal.READY)
    fun marked(@ReadInput input: String = "default") = input
}

class TimedProperty {
    @ReadProperty(PropertySignal.READY)
    @get:ReadGetter(GetterSignal.READY)
    @set:ReadSetter(SetterSignal.READY)
    var title = "initial"
}

enum class BoundPeer { READY; init { memberEvents += "peer" } }
enum class BoundCtor { READY; init { memberEvents += "ctor" } }
enum class BoundInput { READY; init { memberEvents += "peer-input" } }

annotation class ReadBoundPeer(val signal: BoundPeer)
annotation class ReadBoundCtor(val signal: BoundCtor)
annotation class ReadBoundInput(val signal: BoundInput)
annotation class BoundLabel

class BoundRead @ReadBoundCtor(BoundCtor.READY) constructor() {
    @ReadBoundPeer(BoundPeer.READY) fun sibling() = 0
    @get:BoundLabel var value = "fresh"
}

class BoundWrite {
    @ReadBoundInput(BoundInput.READY) fun sibling() = 1
    @setparam:BoundLabel var value = "fresh"
}

enum class FieldCtor { READY; init { memberEvents += "constructor" } }
enum class FieldMethod { READY; init { memberEvents += "method" } }
enum class FirstField { READY; init { memberEvents += "first" } }
enum class LastField { READY; init { memberEvents += "last" } }
annotation class ReadFieldCtor(val value: FieldCtor = FieldCtor.READY)
annotation class ReadFieldMethod(val value: FieldMethod = FieldMethod.READY)
annotation class ReadFirstField(val value: FirstField = FirstField.READY)
annotation class ReadLastField(val value: LastField = LastField.READY)
@Retention(AnnotationRetention.BINARY) annotation class BinaryRead
@Retention(AnnotationRetention.SOURCE) annotation class SourceRead

enum class CopiedMethod { READY; init { memberEvents += "bridge" } }
enum class CopiedInput { READY; init { memberEvents += "parameter" } }
enum class MovedField { READY; init { memberEvents += "field" } }
annotation class ReadCopied(val value: CopiedMethod = CopiedMethod.READY)
annotation class ReadCopiedInput(val value: CopiedInput = CopiedInput.READY)
annotation class ReadMoved(val value: MovedField = MovedField.READY)

class CompanionScan {
    @get:BoundLabel val marker get() = stored

    companion object {
        @field:ReadMoved @JvmField val stored = 1
        @BoundLabel fun local() = stored
        @JvmStatic @ReadCopied fun copied(@ReadCopiedInput value: Int) = value
    }
}

private fun compareCompanionScan() {
    check(CompanionScan.Companion::local.annotations.single() is BoundLabel)
    val local = memberEvents.toList()
    check(CompanionScan()::marker.getter.annotations.single() is BoundLabel)
    println("case companion-scan $local $memberEvents")
    memberEvents.clear()
}

class FieldOrder @ReadFieldCtor constructor() {
    @field:ReadFirstField private val z = 1
    @ReadFieldMethod fun sibling() = z
    @field:ReadLastField val a = 2
    @get:SourceRead val source = 3
    @get:BinaryRead val binary = 4
    @BinaryRead fun read() = a
}

private fun compareFieldOrder() {
    val owner = FieldOrder()
    check(owner::source.getter.annotations.isEmpty() && memberEvents.isEmpty())
    check(FieldOrder::read.annotations.isEmpty())
    println("case field-order method $memberEvents")
    check(owner::binary.getter.annotations.isEmpty())
    check(owner::a.annotations.isEmpty())
    println("case field-order bound $memberEvents")
    memberEvents.clear()
}

enum class StaticReader { READY; init { memberEvents += "reader" } }
enum class StaticWriter { READY; init { memberEvents += "writer" } }
annotation class ReadStaticPeer(val signal: StaticReader)
annotation class WriteStaticPeer(val signal: StaticWriter)

object TimedStaticRead {
    @ReadStaticPeer(StaticReader.READY) fun peer() = 1
    @JvmStatic var label = "initial"
}

object TimedStaticWrite {
    @WriteStaticPeer(StaticWriter.READY) fun peer() = 2
    @JvmStatic var label = "fresh"
}

private fun compareStaticProperties() {
    val property = TimedStaticRead::class.members.single { it.name == "label" }
    val read = TimedStaticRead::label
    check(read.get() == "initial" && memberEvents.isEmpty())
    check(property.call(TimedStaticRead) == "initial")
    val getter = memberEvents.toList()
    check(read.getter.call() == "initial" && memberEvents == listOf("reader"))
    println("case member-annotations static-getter $getter $memberEvents")
    memberEvents.clear()

    val write = TimedStaticWrite::label
    write.set("direct")
    val writer = write.setter
    check(writer.annotations.isEmpty() && writer.parameters.single().annotations.isEmpty())
    val setter = (TimedStaticWrite::class.members.single { it.name == "label" } as KMutableProperty<*>).setter
    check(memberEvents.isEmpty())
    setter.callBy(mapOf(setter.parameters.first() to TimedStaticWrite, setter.parameters.last() to "unbound"))
    val unbound = memberEvents.toList()
    check(write.get() == "unbound")
    writer.callBy(mapOf(writer.parameters.single() to "bound"))
    check(write.get() == "bound" && memberEvents == listOf("writer"))
    println("case member-annotations static-setter $unbound $memberEvents")
    memberEvents.clear()
}

private fun compareBoundProperties() {
    val owner = BoundRead()
    val property = BoundRead::class.members.single { it.name == "value" } as KMutableProperty<*>
    check(property.getter.annotations.single() is BoundLabel)
    val unbound = memberEvents.toList()
    check(owner::value.getter.annotations.single() is BoundLabel)
    check(memberEvents == listOf("peer", "ctor"))
    println("case member-annotations bound-getter $unbound $memberEvents")
    memberEvents.clear()

    val writer = BoundWrite()::value.setter
    check(memberEvents.isEmpty() && writer.parameters.single().annotations.single() is BoundLabel)
    check(memberEvents == listOf("peer-input"))
    println("case member-annotations bound-input $memberEvents")
    memberEvents.clear()
}

class TimedFailure {
    fun plain() = "ok"

    @ReadBroken(BrokenSignal.READY)
    fun broken(value: String = "default") = value
}

enum class CtorFirst { READY; init { memberEvents += "first" } }
enum class CtorSecond { READY; init { memberEvents += "second" } }
enum class CallFirst { READY; init { memberEvents += "first" } }
enum class CallSecond { READY; init { memberEvents += "second" } }

annotation class ReadCtorFirst(val signal: CtorFirst)
annotation class ReadCtorSecond(val signal: CtorSecond)
annotation class ReadCallFirst(val signal: CallFirst)
annotation class ReadCallSecond(val signal: CallSecond)

class TimedArguments(
    @ReadCtorFirst(CtorFirst.READY) first: String,
    @ReadCtorSecond(CtorSecond.READY) second: Int,
    bare: Boolean,
) {
    val value = read(first, second, bare)
    fun read(@ReadCallFirst(CallFirst.READY) first: String, @ReadCallSecond(CallSecond.READY) second: Int,
             bare: Boolean) = if (bare) first else second.toString()
}

private fun compareArgumentReads() {
    val ctor = TimedArguments::class.constructors.single()
    val instance = ctor.call("ctor", 1, true)
    val arguments = ctor.parameters
    check(instance.value == "ctor" && memberEvents.isEmpty())
    check(arguments.last().annotations.isEmpty())
    println("case member-annotations bare-constructor $memberEvents")
    check(arguments[1].annotations.single() is ReadCtorSecond)
    check(arguments.first().annotations.single() is ReadCtorFirst)
    check(memberEvents == listOf("first", "second"))
    memberEvents.clear()

    val method = TimedArguments::class.members.single { it.name == "read" }
    val parameters = method.parameters
    check(method.call(instance, "method", 2, false) == "2")
    check(parameters.first().annotations.isEmpty() && memberEvents.isEmpty())
    check(parameters.last().annotations.isEmpty())
    println("case member-annotations bare-method $memberEvents")
    check(parameters[2].annotations.single() is ReadCallSecond)
    check(parameters[1].annotations.single() is ReadCallFirst)
    check(memberEvents == listOf("first", "second"))
    memberEvents.clear()
}

enum class OptionalSignal { READY; init { memberEvents += "optional" } }
enum class InlineSignal { READY; init { memberEvents += "inline" } }
enum class MixedSignal { READY; init { memberEvents += "mixed" } }
enum class RequiredSignal { READY; init { memberEvents += "required" } }
enum class PackageSignal { READY; init { memberEvents += "package" } }
enum class StaticSignal { READY; init { memberEvents += "method" } }
enum class StaticInput { READY; init { memberEvents += "input" } }
annotation class ReadOptional(val signal: OptionalSignal)
annotation class ReadInlineDefault(val signal: InlineSignal)
annotation class ReadMixedDefault(val signal: MixedSignal)
annotation class ReadRequired(val signal: RequiredSignal)
annotation class ReadPackage(val signal: PackageSignal)
annotation class ReadStatic(val signal: StaticSignal)
annotation class ReadStaticInput(val signal: StaticInput)

object RequiredCall {
    @JvmStatic @ReadRequired(RequiredSignal.READY) fun run(input: String) = input
}

object OptionalCall {
    @JvmStatic @ReadOptional(OptionalSignal.READY) fun run(input: String = "default") = input
}

@JvmInline value class TimedCode(val id: Int)

object InlineCall {
    @JvmStatic @ReadInlineDefault(InlineSignal.READY)
    fun run(input: String, code: TimedCode? = null) = input + (code?.id ?: 0)
}

object MixedCall {
    @JvmStatic @ReadMixedDefault(MixedSignal.READY)
    fun run(input: String, code: TimedCode = TimedCode(1), other: Int = 2) = input + (code.id + other)
}

object AnnotatedCall {
    @JvmStatic @ReadStatic(StaticSignal.READY)
    fun run(@ReadStaticInput(StaticInput.READY) input: String, bare: Int) = input.repeat(bare)
}

@ReadPackage(PackageSignal.READY) fun timedPackage(input: String = "default") = input

private class LoggedArguments(private val key: KParameter) : Map<KParameter, String> by mapOf(key to "explicit") {
    override fun containsKey(key: KParameter): Boolean {
        memberEvents += "contains"
        return key == this.key
    }
    override fun get(key: KParameter): String {
        memberEvents += "get"
        check(key == this.key)
        return "explicit"
    }
}

private fun compareStaticCalls() {
    val required = RequiredCall::run
    check(runCatching { required.callBy(emptyMap()) }.exceptionOrNull() is IllegalArgumentException)
    check(memberEvents.isEmpty())
    check(required.callBy(LoggedArguments(required.parameters.single())) == "explicit")
    println("case member-annotations required $memberEvents")
    memberEvents.clear()
    val optional = OptionalCall::run
    check(optional.callBy(LoggedArguments(optional.parameters.single())) == "explicit")
    println("case member-annotations optional $memberEvents")
    memberEvents.clear()
    val valueOnly = InlineCall::run
    check(runCatching { valueOnly.callBy(emptyMap()) }.exceptionOrNull() is IllegalArgumentException)
    check(memberEvents.isEmpty())
    check(valueOnly.callBy(LoggedArguments(valueOnly.parameters.first())) == "explicit0")
    println("case member-annotations inline-default $memberEvents")
    memberEvents.clear()
    val mixed = MixedCall::run
    check(mixed.callBy(LoggedArguments(mixed.parameters.first())) == "explicit3")
    println("case member-annotations mixed-default $memberEvents")
    memberEvents.clear()
    val top = ::timedPackage
    check(top.callBy(emptyMap()) == "default")
    println("case member-annotations package $memberEvents")
    check(top.annotations.single() is ReadPackage)
    check(memberEvents == listOf("package"))
    memberEvents.clear()
    val method = AnnotatedCall::class.members.single { it.name == "run" }
    val inputs = method.parameters
    check(inputs.first().annotations.isEmpty() && memberEvents.isEmpty())
    check(inputs.last().annotations.isEmpty())
    println("case member-annotations static-argument $memberEvents")
    check(runCatching { method.call() }.exceptionOrNull() is IllegalArgumentException)
    check(memberEvents == listOf("method", "input"))
    check(inputs[1].annotations.single() is ReadStaticInput)
    check(method.call(AnnotatedCall, "x", 2) == "xx")
    memberEvents.clear()
}

fun compareMemberAnnotations() {
    compareInheritedAnyAnnotations()
    compareCompanionScan()
    compareFieldOrder()
    compareStaticProperties()
    compareBoundProperties()
    compareStaticCalls()
    compareArgumentReads()
    val ctor = TimedMember::class.constructors.single()
    val owner = ctor.callBy(emptyMap())
    check(owner.id == "fresh" && memberEvents.isEmpty())
    val method = TimedMember::class.members.single { it.name == "marked" }
    val (receiver, input) = method.parameters
    check(input.isOptional && method.callBy(mapOf(receiver to owner, input to "explicit")) == "explicit")
    check(memberEvents.isEmpty())
    println("case member-annotations explicit $memberEvents")
    check(ctor.annotations.single() is ReadConstructor)
    println("case member-annotations constructor $memberEvents")
    val result = method.callBy(mapOf(receiver to owner))
    println("case member-annotations default $result $memberEvents")
    check(method.annotations.single() is ReadMethod)
    check((input.annotations.single() as ReadInput).signals.values.single().name == "READY")
    println("case member-annotations input $memberEvents")
    memberEvents.clear()

    val item = TimedProperty()
    val property = TimedProperty::class.members.single { it.name == "title" } as KMutableProperty<*>
    property.setter.call(item, "changed")
    check(property.getter.call(item) == "changed" && memberEvents.isEmpty())
    check(property.getter.annotations.single() is ReadGetter)
    // Two processes can enumerate the same class in different orders.
    if ("setter" in memberEvents) {
        val order = MemberOrder.names(TimedProperty::class.java).mapNotNull {
            when (it) {
                "getTitle" -> "getter"
                "setTitle" -> "setter"
                "getTitle\$annotations" -> "property"
                else -> null
            }
        }
        check(memberEvents == order) { "$memberEvents != $order" }
    } else check(memberEvents == listOf("getter"))
    println("case member-annotations getter " + ("getter" in memberEvents) + "/" + ("setter" in memberEvents))
    check(property.setter.annotations.single() is ReadSetter)
    check(property.annotations.single() is ReadProperty)
    check(memberEvents.size == 3 && memberEvents.toSet() == setOf("getter", "setter", "property"))
    memberEvents.clear()

    val value = TimedFailure()
    val members = TimedFailure::class.members
    val broken = members.single { it.name == "broken" }
    val plain = members.single { it.name == "plain" }
    check(plain.call(value) == "ok" && broken.call(value, "before") == "before" && memberEvents.isEmpty())
    val failure = runCatching { broken.callBy(mapOf(broken.parameters.first() to value)) }.exceptionOrNull()
    check(failure is ExceptionInInitializerError && failure.cause?.message == "member annotation")
    val repeated = runCatching { broken.annotations }.exceptionOrNull()
    check(plain.call(value) == "ok" && broken.call(value, "after") == "after")
    println("case member-annotations retry " + repeated?.javaClass?.simpleName + " " + memberEvents)
}
