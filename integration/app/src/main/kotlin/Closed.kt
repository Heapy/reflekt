package demo

import io.heapy.reflekt.*
import io.heapy.reflekt.index.installReflektIndex

object Closed {
    @JvmStatic fun main(args: Array<String>) {
        check(runCatching { installReflektIndex() }.isFailure)
        check(Reflekt.findClass("shared.Remote") == shared.Remote::class)
        val user = requireNotNull(Reflekt.findClass("demo.User"))
        check(user.isData && user.constructors.single().call("Ada", 42) == User("Ada"))
        check(indexedObjects() == listOf("local", "remote"))
        check(Reflekt.createInstance<User>(mapOf("name" to "Ada")) == User("Ada"))
        contextualWelcome()
        println("Linked registry OK")
    }
}
