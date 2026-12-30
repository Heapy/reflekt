package kotlinx.reflect.lite.jvm

import kotlinx.reflect.lite.KClass
import kotlinx.reflect.lite.KDeclarationContainer

class Entry {
    companion object
}
class Plain

private var reads = 0

val KDeclarationContainer.companionObject: KClass<*>?
    get() {
        reads += 1
        return null
    }

fun main() {
    val first = Entry::class.java.kotlin
    val second = Plain::class.java.kotlin
    val entry = first.companionObject
    val plain = second.companionObject
    println("owners|${entry == null}|${plain == null}|$reads")
}
