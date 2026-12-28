@file:JvmName("Bundle")
@file:JvmMultifileClass

package query

@JvmName("next")
fun answer(value: Int = 41) = value + 1
fun answerRef() = ::answer

private fun secret() = 1
private val tag get() = "left"
fun leftFunction() = ::secret
fun leftProperty() = ::tag
