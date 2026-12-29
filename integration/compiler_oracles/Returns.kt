@file:JvmName("Messages")
@file:JvmMultifileClass

package boundary

@get:JvmName("readSequence")
@set:JvmName("recordSequence")
var batchId = 1

val topic get() = ::subject
val counter get() = ::batchId
val route get() = String::sendTo
