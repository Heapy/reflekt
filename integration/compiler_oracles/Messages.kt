@file:JvmName("Messages")
@file:JvmMultifileClass

package boundary

@get:JvmName("readSubject")
val subject = "mail"

@JvmName("sendText")
fun deliver(value: String) = "$subject:$value"

fun String.sendTo(user: String) = "$user:$this"

internal fun localOnly() = -1
