package cases

import kotlin.reflect.KMutableProperty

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

class TimedMember @ReadConstructor(ConstructorSignal.READY) constructor() {
    @ReadMethod(MethodSignal.READY)
    fun marked(@ReadInput input: String = "default") = input
}

class TimedProperty {
    @ReadProperty(PropertySignal.READY)
    @get:ReadGetter(GetterSignal.READY)
    @set:ReadSetter(SetterSignal.READY)
    var title = "initial"
}

class TimedFailure {
    fun plain() = "ok"

    @ReadBroken(BrokenSignal.READY)
    fun broken(value: String = "default") = value
}

fun compareMemberAnnotations() {
    val ctor = TimedMember::class.constructors.single()
    val owner = ctor.call()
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
        val order = TimedProperty::class.java.declaredMethods.mapNotNull {
            when (it.name) {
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
