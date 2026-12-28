@file:JvmName("Facade")
@file:JvmMultifileClass

package cases.staticinit

val partState = breakOwner("part")
fun brokenPart(arg: Int = note("part-argument")) = arg
