package shared

// A child cannot copy either the private annotation or the private class literal.
private annotation class Slot(val value: String)
private class Token
annotation class Read(val value: String, val token: kotlin.reflect.KClass<*>)
@Repeatable annotation class Step(val value: String)

fun List<Annotation>.slot() = mapNotNull {
    when (it) {
        is Slot -> it.value
        is Step -> it.value
        else -> null
    }
}.joinToString("+")
fun List<Annotation>.read() = filterIsInstance<Read>().single().let { it.value + ":" + it.token.simpleName }

interface HiddenPort<T> {
    @Slot("port-REVISION") @Step("one") @Step("two-REVISION")
    fun exchange(@Step("three") @Step("four-REVISION") @Slot("arg-REVISION") value: T): T

    @Slot("title-REVISION") @get:Read("projection-REVISION", Token::class)
    val title: T

    @Slot("item-REVISION") @get:Slot("get-REVISION")
    @get:Step("five") @get:Step("six-REVISION")
    @set:Step("seven") @set:Step("eight-REVISION")
    @set:Slot("set-REVISION") @setparam:Slot("value-REVISION")
    var status: T
}

// The next interface shares JVM keys with the class, but has no implementation.
interface HiddenAlias {
    @Slot("alias-REVISION") fun exchange(@Slot("alias-arg-REVISION") value: String): String

    @Slot("alias-title-REVISION") @get:Read("alias-projection-REVISION", Token::class)
    val title: String

    @Slot("alias-item-REVISION") @get:Slot("alias-get-REVISION")
    @set:Slot("alias-set-REVISION") @setparam:Slot("alias-value-REVISION")
    var status: String
}

open class HiddenService {
    @Slot("class-REVISION") open fun exchange(@Slot("input-REVISION") value: String) = value

    @Slot("class-title-REVISION") @get:Read("reader-REVISION", Token::class)
    open var title = "title"

    @Slot("state-REVISION") @get:Slot("reader-REVISION")
    @set:Slot("writer-REVISION") @setparam:Slot("write-REVISION")
    open var status = "state"
}
