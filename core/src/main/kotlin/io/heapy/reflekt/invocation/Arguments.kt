package io.heapy.reflekt.invocation

// Match KCallable.call directly, including the trailing continuation of a suspend call.
public typealias Arguments = Array<out Any?>

internal val omittedArgument = Any()
public fun isArgumentOmitted(args: Arguments, index: Int): Boolean = args[index] === omittedArgument

// JVM invocation accepts widening conversions for primitive parameters only. Use typed return values
// so the generated invoker need not box a converted argument or retry a user call after a failed cast.
public fun shortArgument(value: Any?): Short = when (value) {
    is Short -> value
    is Byte -> value.toShort()
    else -> throw IllegalArgumentException()
}
public fun intArgument(value: Any?): Int = when (value) {
    is Int -> value
    is Char -> value.code
    else -> shortArgument(value).toInt()
}
public fun longArgument(value: Any?): Long = if (value is Long) value else intArgument(value).toLong()
public fun floatArgument(value: Any?): Float = if (value is Float) value else longArgument(value).toFloat()
public fun doubleArgument(value: Any?): Double = when (value) {
    is Double -> value
    is Float -> value.toDouble()
    else -> longArgument(value).toDouble()
}
