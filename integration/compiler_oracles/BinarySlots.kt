package boundary

import kotlin.reflect.KClass

class Sentinel
private class Hidden

annotation class Axis(val type: KClass<*> = Array<Hidden>::class)

class Shelf {
    fun read() = "empty"
    private fun read(id: Int) = id.toString()
    fun visible() = "visible"
}
