package shared

// Only the frozen child has the actual JVM bridge. Its provider cannot name the private annotations.
private val initialized = mutableListOf<String>()
val annotationLoads: List<String> get() = initialized

enum class OnCall { YES; init { initialized += "method" } }
enum class OnArgument { YES; init { initialized += "input" } }
enum class OnProperty { YES; init { initialized += "property" } }
enum class OnGetter { YES; init { initialized += "getter" } }
enum class OnSetter { YES; init { initialized += "setter" } }
enum class OnValue { YES; init { initialized += "value" } }

private annotation class CallMark(val signal: OnCall)
private annotation class ArgumentMark(val signal: OnArgument)
private annotation class PropertyMark(val signal: OnProperty)
private annotation class GetterMark(val signal: OnGetter)
private annotation class SetterMark(val signal: OnSetter)
private annotation class ValueMark(val signal: OnValue)

interface DelayedPort<T> {
    @CallMark(OnCall.YES)
    fun echo(@ArgumentMark(OnArgument.YES) input: T): T

    @PropertyMark(OnProperty.YES)
    @get:GetterMark(OnGetter.YES)
    @set:SetterMark(OnSetter.YES)
    @setparam:ValueMark(OnValue.YES)
    var text: T
}

open class LabelService {
    open fun echo(input: String) = input
    open var text = "ready"
}
