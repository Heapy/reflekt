@file:JvmName("BundleLate")
@file:JvmMultifileClass
package cases.staticinit

val partReady = note("part")
fun latePart(first: Int = note("default"), last: Int) = first + last + note("body")
