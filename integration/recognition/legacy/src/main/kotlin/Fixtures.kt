package support

import kotlinx.reflect.lite.jvm.kotlin

class Text : CharSequence by "value"
class Items : Iterable<String> by listOf("entry")

fun text() = Text::class.java.kotlin.constructors.single()
fun items() = Items::class.java.kotlin.constructors.single()
