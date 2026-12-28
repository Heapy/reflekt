package boundary

import kotlin.reflect.KMutableProperty
import kotlin.reflect.full.declaredMemberExtensionProperties
import kotlin.reflect.full.declaredMemberProperties
import kotlin.reflect.jvm.isAccessible

class Cabinet {
    var count: Int = 0
        private set
    var state: String = "closed"
        private set(value) {
            field = value
            count++
        }
    lateinit var tag: String
    private val secret = "L"
    val deferred by lazy { "value".also { count++ } }
    private val scores = mutableMapOf<String, Int>()
    var String.score: Int
        get() = scores[this] ?: 0
        set(value) { scores[this] = value }
}

fun main() {
    val subject = Cabinet()
    val fields = Cabinet::class.declaredMemberProperties.associateBy { it.name }
    val state = fields.getValue("state") as KMutableProperty<*>
    val setter = state.setter
    val before = setter.isAccessible
    setter.isAccessible = true
    setter.call(subject, "open")
    val open = state.getter.call(subject)
    setter.isAccessible = false
    val secret = fields.getValue("secret")
    secret.isAccessible = true
    val locked = secret.get(subject)
    val deferred = fields.getValue("deferred")
    deferred.isAccessible = true
    val delegate = deferred.getDelegate(subject) as Lazy<*>
    val ready = delegate.isInitialized()
    val text = deferred.get(subject)
    val score = Cabinet::class.declaredMemberExtensionProperties.single() as KMutableProperty<*>
    score.setter.call(subject, "key", 7)
    val value = score.getter.call(subject, "key")
    val late = fields.values.filter { it.isLateinit }.map { it.name }.sorted()
    println("accessors.read|$before:$open:${setter.isAccessible}|$locked:$ready:$text:${delegate.isInitialized()}|" +
        "${subject.count}|$value|$late")
}
