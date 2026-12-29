@file:JvmName("Messages")
@file:JvmMultifileClass

package boundary

fun deliver(value: Int) = value * 7

private fun internalOnly() = 0

inline fun <reified T> token() = T::class
