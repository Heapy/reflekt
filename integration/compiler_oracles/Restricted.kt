package boundary

import kotlin.reflect.full.allSupertypes
import kotlin.reflect.full.declaredMemberExtensionProperties
import kotlin.reflect.full.memberProperties
import kotlin.reflect.full.primaryConstructor

open class Parent {
    protected val secret = "concealed"
}

class Child : Parent()

class PrivateReader {
    private val String.lengthCopy: Int get() = length
}

class Delegated {
    val String.delayed: Int by lazy { 2 }
}

class PrivateWriter {
    var String.number: Int
        get() = length
        private set(value) { check(value == length) }
}

class Secondary {
    constructor()
}

class Private private constructor()

internal interface Internal
internal interface Middle : Internal
internal class Tail : Middle

fun main() {
    val inherited = Child::class.memberProperties.map { it.name }.sorted()
    val reader = PrivateReader::class.declaredMemberExtensionProperties
    val lazy = Delegated::class.declaredMemberExtensionProperties
    val writer = PrivateWriter::class.declaredMemberExtensionProperties
    val members = shapes(reader + lazy + writer)
    val absent = Secondary::class.primaryConstructor == null
    val hidden = Private::class.primaryConstructor?.visibility
    val supers = Tail::class.allSupertypes.map { it.toString() }.sorted()
    println("restricted.shapes|$inherited|$members|$absent|$hidden|$supers")
}

private fun shapes(properties: Collection<kotlin.reflect.KProperty<*>>) =
    properties.map { "${it.name}:${it is kotlin.reflect.KProperty2<*, *, *>}" }.sorted()
