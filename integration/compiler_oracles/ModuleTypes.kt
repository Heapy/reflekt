package boundary

import kotlin.reflect.KClass

annotation class Shape(val type: KClass<*>)

@Shape(Array<Array<String>>::class)
internal class Parcel

sealed interface Tree {
    object Leaf : Tree
    class Branch : Tree
    object Factory
}

class Destination(val code: String = "default") {
    constructor(code: CharSequence) : this("wide:$code")
}
