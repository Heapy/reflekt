@file:JvmName("Bundle")
@file:JvmMultifileClass

package query

@get:JvmName("readLabel")
@set:JvmName("writeLabel")
var label = "title"
fun labelRef() = ::label

private fun secret() = 2
private val tag get() = "right"
fun rightFunction() = ::secret
fun rightProperty() = ::tag
