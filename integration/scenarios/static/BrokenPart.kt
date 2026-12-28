@file:JvmName("Facade")
@file:JvmMultifileClass

package cases.staticinit

val partState = breakOwner("part")
fun brokenPart(arg: Int = note("part-argument")) = arg

// K2 suffixes private functions in a package part, including a generated initializer guard.
@JvmName("\$reflekt\$initialize\$Facade__BrokenPartKt")
fun occupiedPart() { error("name collision") }
