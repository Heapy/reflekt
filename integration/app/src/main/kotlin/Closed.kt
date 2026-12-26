package demo

import org.jetbrains.reflekt.*

object Closed {
    @JvmStatic fun main(args: Array<String>) {
        check(runCatching { installReflektIndex() }.isFailure)
        check(Reflekt.findClass("shared.Remote") == shared.Remote::class)
        check(indexedObjects() == listOf("local", "remote"))
        check(Reflekt.createInstance<User>(mapOf("name" to "Ada")) == User("Ada"))
        println("Linked registry OK")
    }
}
